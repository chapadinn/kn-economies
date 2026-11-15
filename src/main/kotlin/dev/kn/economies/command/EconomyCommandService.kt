package dev.kn.economies.command

import dev.kn.economies.*
import dev.kn.economies.storage.*
import java.util.Locale
import java.util.UUID
import org.bukkit.Bukkit
import org.bukkit.command.Command
import org.bukkit.command.CommandExecutor
import org.bukkit.command.CommandMap
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import org.bukkit.OfflinePlayer



/** Handles /pay and the per-currency player/admin commands. */
internal class EconomyCommandService(private val plugin: KnEconomies) : CommandExecutor {
    private var commandMap: CommandMap? = null
    private val registered = mutableListOf<Command>()

    override fun onCommand(sender: CommandSender, command: Command, label: String, args: Array<out String>): Boolean {
        if (command.name.equals("pay", true)) pay(sender, args)
        return true
    }

    fun registerCurrencyCommands() {
        unregisterCurrencyCommands()
        try {
            val map = commandMap ?: (plugin.server.javaClass.getMethod("getCommandMap").invoke(plugin.server) as CommandMap)
                .also { commandMap = it }
            val used = mutableSetOf<String>()
            plugin.currencyIds().forEach { currency ->
                val label = plugin.config.getString("currencies.$currency.command", currency)!!.lowercase(Locale.ROOT)
                val admin = plugin.config.getString("currencies.$currency.admin-command", "${label}admin")!!.lowercase(Locale.ROOT)
                listOf(label to false, admin to true).forEach { (name, isAdmin) ->
                    if (!name.matches(Regex("[a-z0-9_-]+")) || !used.add(name)) {
                        plugin.logger.warning("Invalid or duplicate economy command '$name' for currency '$currency'.")
                        return@forEach
                    }
                    val command = CurrencyCommand(name, currency, isAdmin)
                    if (map.register("kneeconomies", command)) registered += command
                    else plugin.logger.warning("Could not register /$name; that command is already owned by another plugin.")
                }
            }
        } catch (exception: Exception) {
            plugin.logger.severe("Unable to register currency commands: ${exception.message}")
        }
    }

    fun unregisterCurrencyCommands() {
        val map = commandMap ?: return
        registered.forEach { runCatching { it.unregister(map) } }
        runCatching {
            val field = map.javaClass.getDeclaredField("knownCommands").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val known = field.get(map) as MutableMap<String, Command>
            known.entries.removeIf { it.value in registered }
        }
        registered.clear()
    }

    private fun executeCurrency(sender: CommandSender, label: String, currency: String, admin: Boolean, args: Array<out String>) {
        if (admin) admin(sender, label, currency, args) else balance(sender, label, currency, args)
    }

    private fun balance(sender: CommandSender, label: String, currency: String, args: Array<out String>) {
        if (args.size == 1 && args[0].equals("top", true)) { plugin.topMenu.open(sender, currency, 0); return }
        if (args.isEmpty()) {
            val player = sender as? OfflinePlayer
            if (player == null) { sender.sendMessage("Uso: /$label [ver <jogador>|top]"); return }
            showBalance(sender, player, currency)
            return
        }
        if (args.size != 2 || !args[0].equals("ver", true)) {
            sender.sendMessage("Uso: /$label [ver <jogador>|top]"); return
        }
        val target = Bukkit.getPlayerExact(args[1]) ?: Bukkit.getOfflinePlayer(args[1])
        if (target.name == null && target.uniqueId == UUID(0, 0)) { sender.sendMessage(plugin.message("player-not-found")); return }
        val playerSender = sender as? Player
        if (playerSender != null && target.uniqueId != playerSender.uniqueId && !sender.hasPermission("kneeconomies.balance.others")) {
            sender.sendMessage(plugin.message("no-permission")); return
        }
        showBalance(sender, target, currency)
    }

    private fun showBalance(sender: CommandSender, target: OfflinePlayer, currency: String) {
        try {
            val amount = plugin.balance(target, currency)
            sender.sendMessage(plugin.message("balance", "player" to (target.name ?: "Unknown"), "formatted" to plugin.format(currency, amount)))
        } catch (exception: Exception) {
            plugin.storageFailed(exception)
            sender.sendMessage(plugin.message("invalid-amount"))
        }
    }

    private fun pay(sender: CommandSender, args: Array<out String>) {
        val from = sender as? Player ?: run { sender.sendMessage("Este comando precisa ser usado por um jogador."); return }
        if (args.size !in 2..3) { sender.sendMessage("Uso: /pay <jogador> <valor> [moeda]"); return }
        val to = Bukkit.getPlayerExact(args[0]) ?: run { sender.sendMessage(plugin.message("player-not-found")); return }
        if (from.uniqueId == to.uniqueId) { sender.sendMessage(plugin.message("cannot-pay-self")); return }
        val currency = args.getOrNull(2)?.lowercase() ?: plugin.primaryCurrency()
        if (!plugin.isCurrency(currency)) {
            sender.sendMessage(plugin.message("invalid-currency", "currencies" to plugin.currencyIds().joinToString(", "))); return
        }
        val parsed = args[1].replace(',', '.').toDoubleOrNull()
        if (parsed == null || !parsed.isFinite() || parsed <= 0) { sender.sendMessage(plugin.message("invalid-amount")); return }
        val amount = plugin.round(currency, parsed)
        if (amount <= 0) { sender.sendMessage(plugin.message("invalid-amount")); return }
        try {
            plugin.requireStorage().createAccount(from.uniqueId, from.name, currency, plugin.starting(currency))
            plugin.requireStorage().createAccount(to.uniqueId, to.name, currency, plugin.starting(currency))
            plugin.requireStorage().transfer(from.uniqueId, from.name, to.uniqueId, to.name, currency, amount)
            val formatted = plugin.format(currency, amount)
            from.sendMessage(plugin.message("paid", "formatted" to formatted, "player" to to.name))
            to.sendMessage(plugin.message("received", "formatted" to formatted, "player" to from.name))
        } catch (exception: InsufficientBalanceException) {
            sender.sendMessage(plugin.message("insufficient", "balance" to plugin.format(currency, exception.currentBalance)))
        } catch (exception: Exception) {
            plugin.storageFailed(exception)
            sender.sendMessage(plugin.message("invalid-amount"))
        }
    }

    private fun admin(sender: CommandSender, label: String, currency: String, args: Array<out String>) {
        if (!sender.hasPermission("kneeconomies.admin")) { sender.sendMessage(plugin.message("no-permission")); return }
        if (args.size == 1 && args[0].equals("reload", true)) {
            plugin.reloadConfig()
            registerCurrencyCommands()
            plugin.reloadStorage()
            sender.sendMessage(plugin.message("reloaded"))
            return
        }
        if (args.size != 3 || args[0].lowercase() !in setOf("give", "take", "set")) {
            sender.sendMessage("Uso: /$label <give|take|set> <jogador> <valor> ou /$label reload"); return
        }
        val target = Bukkit.getPlayerExact(args[1]) ?: Bukkit.getOfflinePlayer(args[1])
        if (target.name == null && target.uniqueId == UUID(0, 0)) { sender.sendMessage(plugin.message("player-not-found")); return }
        val amount = args[2].replace(',', '.').toDoubleOrNull()
        if (amount == null || !amount.isFinite() || amount < 0) { sender.sendMessage(plugin.message("invalid-amount")); return }
        try {
            val name = target.name ?: args[1]
            plugin.requireStorage().createAccount(target.uniqueId, name, currency, plugin.starting(currency))
            val rounded = plugin.round(currency, amount)
            val newBalance = when (args[0].lowercase()) {
                "give" -> plugin.requireStorage().change(target.uniqueId, name, currency, rounded, "admin_give")
                "take" -> plugin.requireStorage().change(target.uniqueId, name, currency, -rounded, "admin_take")
                else -> plugin.requireStorage().setBalance(target.uniqueId, name, currency, rounded, "admin_set")
            }
            sender.sendMessage(plugin.message("economy-updated", "player" to name, "formatted" to plugin.format(currency, newBalance)))
        } catch (exception: InsufficientBalanceException) {
            sender.sendMessage(plugin.message("insufficient", "balance" to plugin.format(currency, exception.currentBalance)))
        } catch (exception: Exception) {
            plugin.storageFailed(exception)
            sender.sendMessage(plugin.message("invalid-amount"))
        }
    }

    private inner class CurrencyCommand(name: String, private val currency: String, private val admin: Boolean) : Command(name) {
        init { permission = if (admin) "kneeconomies.admin" else "kneeconomies.balance" }
        override fun execute(sender: CommandSender, commandLabel: String, args: Array<out String>): Boolean {
            executeCurrency(sender, commandLabel, currency, admin, args)
            return true
        }
        override fun tabComplete(sender: CommandSender, alias: String, args: Array<out String>): List<String> {
            if (args.size == 1) return (if (admin) listOf("give", "take", "set", "reload") else listOf("ver", "top"))
                .filter { it.startsWith(args[0], true) }
            val wantsPlayer = (admin && args.size == 2 && args[0].lowercase() in setOf("give", "take", "set")) ||
                (!admin && args.size == 2 && args[0].equals("ver", true))
            return if (wantsPlayer) Bukkit.getOnlinePlayers().map { it.name }.filter { it.startsWith(args[1], true) } else emptyList()
        }
    }
}