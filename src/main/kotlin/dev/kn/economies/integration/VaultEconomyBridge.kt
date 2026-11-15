package dev.kn.economies.integration

import dev.kn.economies.*
import dev.kn.economies.storage.*
import java.lang.reflect.Proxy
import org.bukkit.Bukkit
import org.bukkit.OfflinePlayer
import org.bukkit.plugin.ServicePriority



/** Exposes the configured primary currency through Vault without a hard compile dependency. */
internal class VaultEconomyBridge(private val plugin: KnEconomies) {
    private var proxy: Any? = null

    fun register() {
        try {
            val economyClass = Class.forName("net.milkbowl.vault.economy.Economy")
            val handler = java.lang.reflect.InvocationHandler { _, method, rawArgs ->
                val args = rawArgs ?: emptyArray()
                val playerArg = args.firstOrNull { it is OfflinePlayer || it is String }
                val name = method.name
                val currency = (args.filterIsInstance<String>().getOrNull(if (playerArg is String) 1 else 0))
                    ?.takeIf(plugin::isCurrency) ?: plugin.primaryCurrency()
                val player = when (playerArg) {
                    is OfflinePlayer -> playerArg
                    is String -> Bukkit.getOfflinePlayer(playerArg)
                    else -> null
                }
                val amount = args.lastOrNull { it is Number } as? Number
                when (name) {
                    "isEnabled" -> true
                    "getName" -> "KN-Economies"
                    "hasBankSupport" -> false
                    "fractionalDigits" -> plugin.decimals(currency)
                    "format" -> amount?.toDouble()?.let { plugin.rendered(plugin.format(currency, it)) } ?: ""
                    "currencyNamePlural" -> plugin.config.getString("currencies.$currency.plural", currency) ?: currency
                    "currencyNameSingular" -> plugin.config.getString("currencies.$currency.singular", currency) ?: currency
                    "getBanks" -> emptyList<String>()
                    "hasAccount", "createPlayerAccount" -> player?.let { plugin.hasAccount(it, currency) } ?: false
                    "getBalance" -> player?.let { plugin.balance(it, currency) } ?: 0.0
                    "has" -> player != null && amount != null && plugin.balance(player, currency) >= amount.toDouble()
                    "depositPlayer", "withdrawPlayer" -> transact(name, player, amount, currency)
                    "createBank", "deleteBank", "bankBalance", "bankHas", "bankWithdraw", "bankDeposit", "isBankOwner", "isBankMember" ->
                        response(0.0, 0.0, "NOT_IMPLEMENTED", "Bank accounts are not supported")
                    "toString" -> "KN-Economies Vault provider"
                    "hashCode" -> System.identityHashCode(proxy)
                    "equals" -> proxy === args.firstOrNull()
                    else -> when (method.returnType) {
                        java.lang.Boolean.TYPE -> false
                        java.lang.Integer.TYPE -> 0
                        java.lang.Double.TYPE -> 0.0
                        else -> null
                    }
                }
            }
            proxy = Proxy.newProxyInstance(economyClass.classLoader, arrayOf(economyClass), handler)
            @Suppress("UNCHECKED_CAST")
            plugin.server.servicesManager.register(economyClass as Class<Any>, proxy!!, plugin, ServicePriority.Highest)
            plugin.logger.info("Vault provider registered for primary currency '${plugin.primaryCurrency()}'.")
        } catch (exception: Exception) {
            plugin.logger.warning("Vault API unavailable; KN-Tags purchases will not have economy access: ${exception.message}")
        }
    }

    fun unregister() {
        val registered = proxy ?: return
        runCatching {
            @Suppress("UNCHECKED_CAST")
            plugin.server.servicesManager.unregister(Class.forName("net.milkbowl.vault.economy.Economy") as Class<Any>, registered)
        }
        proxy = null
    }

    private fun transact(method: String, player: OfflinePlayer?, amount: Number?, currency: String): Any {
        val requested = amount?.toDouble() ?: 0.0
        if (player == null || requested < 0 || !requested.isFinite()) return response(0.0, 0.0, "FAILURE", "Invalid player or amount")
        return try {
            val rounded = plugin.round(currency, requested)
            val playerName = player.name ?: "Unknown"
            plugin.requireStorage().createAccount(player.uniqueId, playerName, currency, plugin.starting(currency))
            val delta = if (method == "depositPlayer") rounded else -rounded
            val balance = plugin.requireStorage().change(player.uniqueId, playerName, currency, delta, "vault_${method.removeSuffix("Player").lowercase()}")
            response(rounded, balance, "SUCCESS", null)
        } catch (exception: InsufficientBalanceException) {
            response(0.0, exception.currentBalance, "FAILURE", "Insufficient funds")
        } catch (exception: Exception) {
            plugin.storageFailed(exception)
            response(0.0, 0.0, "FAILURE", exception.message ?: "Storage unavailable")
        }
    }

    private fun response(amount: Double, balance: Double, type: String, error: String?): Any {
        val responseClass = Class.forName("net.milkbowl.vault.economy.EconomyResponse")
        val responseType = Class.forName("net.milkbowl.vault.economy.EconomyResponse\$ResponseType")
        val enumValue = responseType.enumConstants.first { (it as Enum<*>).name == type }
        return responseClass.getConstructor(Double::class.javaPrimitiveType, Double::class.javaPrimitiveType, responseType, String::class.java)
            .newInstance(amount, balance, enumValue, error)
    }
}