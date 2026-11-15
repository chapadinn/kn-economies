package dev.kn.economies.menu

import dev.kn.economies.*
import dev.kn.economies.storage.*
import org.bukkit.Bukkit
import org.bukkit.command.CommandSender
import org.bukkit.event.EventHandler
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.event.Listener
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.InventoryHolder
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.meta.SkullMeta
import org.bukkit.Material



private const val MENU_SIZE = 45
private const val PREVIOUS = 16
private const val SWITCH = 25
private const val NEXT = 34
private val rankingSlots = (1..3).flatMap { row -> (1..5).map { column -> row * 9 + column } }

private class TopHolder(val currency: String, val page: Int, val hasNext: Boolean, val nextCurrency: String) : InventoryHolder {
    lateinit var menu: Inventory
    override fun getInventory(): Inventory = menu
}

/** Builds and handles the paginated skull inventory for currency rankings. */
internal class TopBalanceMenu(private val plugin: KnEconomies) : Listener {
    fun open(sender: CommandSender, currency: String, page: Int) {
        val player = sender as? org.bukkit.entity.Player ?: run { sender.sendMessage("O ranking precisa ser aberto por um jogador."); return }
        if (!player.hasPermission("kneeconomies.baltop")) { player.sendMessage(plugin.message("no-permission")); return }
        if (!plugin.isCurrency(currency)) {
            sender.sendMessage(plugin.message("invalid-currency", "currencies" to plugin.currencyIds().joinToString(", "))); return
        }
        try {
            val pageSize = plugin.config.getInt("menu.page-size", rankingSlots.size).coerceIn(1, rankingSlots.size)
            val entries = plugin.requireStorage().top(currency, pageSize + 1, page * pageSize)
            val currencies = plugin.currencyIds()
            val nextCurrency = currencies[(currencies.indexOf(currency) + 1) % currencies.size]
            val holder = TopHolder(currency, page, entries.size > pageSize, nextCurrency)
            val title = plugin.config.getString("menu.title", "<gold>TOP {currency}")!!.replace("{currency}", plugin.currencyName(currency))
            holder.menu = Bukkit.createInventory(holder, MENU_SIZE, plugin.rendered(title).take(32))
            val filler = material("menu.filler", Material.AIR)
            if (filler != Material.AIR) {
                val item = item(filler, "<dark_gray> ", emptyList())
                for (slot in 0 until holder.menu.size) holder.menu.setItem(slot, item)
            }
            val head = material("menu.head-material", Material.PLAYER_HEAD)
            entries.take(pageSize).forEachIndexed { index, entry ->
                val stack = item(head, plugin.config.getString("menu.head-name", "<gold>#{rank} <white>{player}")!!
                    .replace("{rank}", (page * pageSize + index + 1).toString()).replace("{player}", entry.name),
                    plugin.config.getStringList("menu.head-lore").map {
                        it.replace("{formatted}", plugin.format(currency, entry.balance)).replace("{currency}", plugin.currencyName(currency))
                    })
                if (stack.itemMeta is SkullMeta) {
                    val meta = stack.itemMeta as SkullMeta
                    meta.owningPlayer = Bukkit.getOfflinePlayer(entry.uuid)
                    stack.itemMeta = meta
                }
                holder.menu.setItem(rankingSlots[index], stack)
            }
            if (page > 0) holder.menu.setItem(PREVIOUS, item(Material.ARROW,
                plugin.config.getString("menu.previous-name", "<yellow>Anterior")!!, emptyList()))
            val info = mutableListOf("<gray>Moeda: <white>${plugin.currencyName(currency)}", "<gray>Página: <white>${page + 1}")
            if (nextCurrency != currency) info += "<yellow>Clique para ver: <white>${plugin.currencyName(nextCurrency)}"
            holder.menu.setItem(SWITCH, item(Material.COMPASS, plugin.config.getString("menu.info-name", "<aqua>Ranking")!!, info))
            if (holder.hasNext) holder.menu.setItem(NEXT, item(Material.ARROW,
                plugin.config.getString("menu.next-name", "<yellow>Próxima")!!, emptyList()))
            player.openInventory(holder.menu)
        } catch (exception: Exception) {
            plugin.storageFailed(exception)
            player.sendMessage(plugin.message("invalid-amount"))
        }
    }

    @EventHandler
    fun onClick(event: InventoryClickEvent) {
        val holder = event.view.topInventory.holder as? TopHolder ?: return
        event.isCancelled = true
        if (event.clickedInventory !== event.view.topInventory) return
        val destination = when (event.rawSlot) {
            PREVIOUS -> if (holder.page > 0) holder.currency to holder.page - 1 else null
            SWITCH -> if (holder.nextCurrency != holder.currency) holder.nextCurrency to 0 else null
            NEXT -> if (holder.hasNext) holder.currency to holder.page + 1 else null
            else -> null
        } ?: return
        val player = event.whoClicked
        Bukkit.getScheduler().runTask(plugin, Runnable {
            if (player.openInventory.topInventory.holder === holder) open(player, destination.first, destination.second)
        })
    }

    @EventHandler
    fun onDrag(event: InventoryDragEvent) {
        if (event.view.topInventory.holder is TopHolder) event.isCancelled = true
    }

    private fun material(path: String, fallback: Material): Material =
        plugin.config.getString(path)?.let(Material::matchMaterial) ?: fallback

    private fun item(material: Material, name: String, lore: List<String>): ItemStack = ItemStack(material).also { stack ->
        stack.itemMeta = stack.itemMeta?.also { meta ->
            meta.setDisplayName(plugin.rendered(name))
            meta.lore = lore.map(plugin::rendered)
        }
    }
}
