package dev.kn.economies

import dev.kn.economies.command.EconomyCommandService
import dev.kn.economies.integration.VaultEconomyBridge
import dev.kn.economies.menu.TopBalanceMenu
import dev.kn.economies.storage.MySqlEconomyStorage
import dev.kn.economies.text.EconomyText
import java.math.BigDecimal
import java.math.RoundingMode
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.OfflinePlayer
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.scheduler.BukkitTask



/** Plugin lifecycle, configuration access and the shared persistence boundary. */
class KnEconomies : JavaPlugin(), Listener {
    internal var storage: MySqlEconomyStorage? = null
        private set
    internal lateinit var text: EconomyText
        private set
    internal lateinit var topMenu: TopBalanceMenu
        private set
    private lateinit var commands: EconomyCommandService
    private lateinit var vault: VaultEconomyBridge
    private var databaseTask: BukkitTask? = null
    private var storageWarningLogged = false

    override fun onEnable() {
        saveDefaultConfig()
        text = EconomyText(this)
        topMenu = TopBalanceMenu(this)
        commands = EconomyCommandService(this)
        vault = VaultEconomyBridge(this)
        getCommand("pay")?.setExecutor(commands)
        server.pluginManager.registerEvents(this, this)
        server.pluginManager.registerEvents(topMenu, this)
        connectStorage()
        vault.register()
        registerPlaceholderExpansion()
        commands.registerCurrencyCommands()
    }

    override fun onDisable() {
        databaseTask?.cancel()
        if (::commands.isInitialized) commands.unregisterCurrencyCommands()
        if (::vault.isInitialized) vault.unregister()
        storage?.close()
    }

    @EventHandler
    fun onJoin(event: PlayerJoinEvent) {
        if (storage == null) return
        runCatching { createAccounts(event.player) }.onFailure(::storageFailed)
    }

    private fun connectStorage() {
        val db = MySqlEconomyStorage(this)
        try {
            db.connect()
            storage = db
            logger.info("Connected to MySQL database ${config.getString("database.name")}; currencies: ${currencyIds().joinToString()}.")
            Bukkit.getOnlinePlayers().forEach(::createAccounts)
        } catch (exception: Exception) {
            db.close()
            logger.severe("MySQL connection failed: ${exception.message}. Economy commands will retry the connection later.")
            scheduleReconnect()
        }
    }

    private fun tryConnect() {
        if (storage != null) { databaseTask?.cancel(); return }
        val db = MySqlEconomyStorage(this)
        try {
            db.connect()
            storage = db
            Bukkit.getOnlinePlayers().forEach(::createAccounts)
            logger.info("MySQL reconnected; balances are available.")
            storageWarningLogged = false
            databaseTask?.cancel()
        } catch (_: Exception) { db.close() }
    }

    private fun scheduleReconnect() {
        if (databaseTask == null || databaseTask?.isCancelled == true) {
            databaseTask = server.scheduler.runTaskTimer(this, Runnable { tryConnect() }, 100L, 1200L)
        }
    }

    private fun createAccounts(player: Player) {
        currencyIds().forEach { currency ->
            requireStorage().createAccount(player.uniqueId, player.name, currency, starting(currency))
        }
    }

    internal fun reloadStorage() {
        databaseTask?.cancel()
        storage?.close()
        storage = null
        connectStorage()
    }

    internal fun balance(player: OfflinePlayer, currency: String): Double =
        requireStorage().balance(player.uniqueId, player.name ?: "Unknown", currency, starting(currency))

    internal fun placeholderBalance(player: OfflinePlayer, currency: String, formatted: Boolean): String {
        val selected = currencyForAlias(currency) ?: primaryCurrency()
        val amount = balance(player, selected)
        return if (formatted) format(selected, amount) else BigDecimal.valueOf(amount).stripTrailingZeros().toPlainString()
    }

    internal fun placeholderRank(player: OfflinePlayer, currency: String): String {
        val selected = currencyForAlias(currency) ?: primaryCurrency()
        balance(player, selected)
        return "#${requireStorage().rank(player.uniqueId, selected)}"
    }

    internal fun hasAccount(player: OfflinePlayer, currency: String): Boolean = runCatching {
        balance(player, currency); true
    }.getOrDefault(false)

    fun transferPlotPayment(from: OfflinePlayer, to: OfflinePlayer, currency: String, amount: Long, receipt: String): Boolean {
        require(isCurrency(currency) && from.uniqueId != to.uniqueId && amount in 1..1_000_000_000)
        return try {
            requireStorage().transfer(from.uniqueId, from.name ?: from.uniqueId.toString(),
                to.uniqueId, to.name ?: to.uniqueId.toString(), currency, amount.toDouble(), receipt)
            true
        } catch (_: dev.kn.economies.storage.InsufficientBalanceException) {
            false
        }
    }

    internal fun requireStorage(): MySqlEconomyStorage = storage ?: throw IllegalStateException("MySQL is unavailable")

    internal fun storageFailed(exception: Throwable) {
        if (!storageWarningLogged) {
            logger.severe("Economy database operation failed: ${exception.message}")
            storageWarningLogged = true
        }
        storage?.close()
        storage = null
        scheduleReconnect()
    }

    internal fun currencyIds(): List<String> = config.getConfigurationSection("currencies")?.getKeys(false)?.toList().orEmpty()
    internal fun currencyForAlias(alias: String): String? = currencyIds().firstOrNull { id ->
        id.equals(alias, true) || config.getString("currencies.$id.command", id).equals(alias, true)
    }
    internal fun primaryCurrency(): String = config.getString("primary-currency", "coins")!!.lowercase()
    internal fun isCurrency(currency: String): Boolean = currencyIds().any { it.equals(currency, true) }
    internal fun decimals(currency: String): Int = config.getInt("currencies.$currency.decimals", 2).coerceIn(0, 4)
    internal fun starting(currency: String): Double = round(currency, config.getDouble("currencies.$currency.starting-balance", 0.0).coerceAtLeast(0.0))
    internal fun round(currency: String, amount: Double): Double = BigDecimal.valueOf(amount).setScale(decimals(currency), RoundingMode.HALF_UP).toDouble()
    internal fun currencyName(currency: String): String = config.getString("currencies.$currency.plural", currency) ?: currency
    internal fun format(currency: String, amount: Double): String = text.format(currency, amount)
    internal fun message(key: String, vararg values: Pair<String, String>): String = text.message(key, *values)
    internal fun rendered(raw: String): String = text.render(raw)

    private fun registerPlaceholderExpansion() {
        if (!server.pluginManager.isPluginEnabled("PlaceholderAPI")) return
        runCatching {
            val expansion = KnEconomiesExpansion(this)
            expansion.register()
            logger.info("PlaceholderAPI expansion registered (balance, formatted and rank placeholders).")
        }.onFailure { logger.warning("Unable to register PlaceholderAPI expansion: ${it.message}") }
    }
}
