package dev.kn.economies.storage

import dev.kn.core.storage.KnDatabase
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.util.UUID
import org.bukkit.plugin.java.JavaPlugin



internal data class BalanceEntry(val uuid: UUID, val name: String, val balance: Double)

internal class MySqlEconomyStorage(private val plugin: JavaPlugin) : AutoCloseable {
    private val lock = Any()
    private var connection: Connection? = null

    fun connect() {
        connection = KnDatabase.connector(plugin)?.invoke() ?: connectLocal()
        synchronized(lock) {
            conn().createStatement().use { statement ->
                statement.executeUpdate(
                    "CREATE TABLE IF NOT EXISTS kn_economy_balances (uuid CHAR(36) NOT NULL, currency VARCHAR(32) NOT NULL, player_name VARCHAR(16) NOT NULL, balance DECIMAL(20,4) NOT NULL DEFAULT 0, updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP, PRIMARY KEY (uuid, currency), INDEX idx_kn_economy_top (currency, balance)) ENGINE=InnoDB"
                )
                statement.executeUpdate(
                    "CREATE TABLE IF NOT EXISTS kn_economy_transactions (id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, uuid CHAR(36) NOT NULL, currency VARCHAR(32) NOT NULL, amount DECIMAL(20,4) NOT NULL, balance_after DECIMAL(20,4) NOT NULL, reason VARCHAR(64) NOT NULL, created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, INDEX idx_kn_economy_history (uuid, currency, created_at)) ENGINE=InnoDB"
                )
            }
        }
    }

    private fun connectLocal(): Connection {
        val db = plugin.config.getString("database.name", "kn_economies")!!.trim()
        require(db.matches(Regex("[A-Za-z0-9_]+"))) { "database.name may contain only letters, numbers, and underscores" }
        val host = plugin.config.getString("database.host", "127.0.0.1")!!.trim()
        val port = plugin.config.getInt("database.port", 3306)
        val username = plugin.config.getString("database.username", "root") ?: "root"
        val password = plugin.config.getString("database.password", "") ?: ""
        val timeout = plugin.config.getInt("database.connect-timeout-ms", 3000).coerceAtLeast(1000)
        val options = "useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC&connectTimeout=$timeout&socketTimeout=$timeout"
        Class.forName("com.mysql.cj.jdbc.Driver")
        DriverManager.getConnection("jdbc:mysql://$host:$port/?$options", username, password).use { admin ->
            admin.createStatement().use { it.executeUpdate("CREATE DATABASE IF NOT EXISTS `$db` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci") }
        }
        return DriverManager.getConnection("jdbc:mysql://$host:$port/$db?$options", username, password)
    }

    fun createAccount(uuid: UUID, name: String, currency: String, initial: Double) = synchronized(lock) {
        conn().prepareStatement("INSERT IGNORE INTO kn_economy_balances (uuid,currency,player_name,balance) VALUES (?,?,?,?)").use {
            it.setString(1, uuid.toString()); it.setString(2, currency); it.setString(3, name.take(16)); it.setDouble(4, initial); it.executeUpdate()
        }
    }

    fun updateName(uuid: UUID, name: String) = synchronized(lock) {
        conn().prepareStatement("UPDATE kn_economy_balances SET player_name=? WHERE uuid=?").use {
            it.setString(1, name.take(16)); it.setString(2, uuid.toString()); it.executeUpdate()
        }
    }

    fun balance(uuid: UUID, name: String, currency: String, initial: Double): Double = synchronized(lock) {
        createAccount(uuid, name, currency, initial)
        conn().prepareStatement("SELECT balance FROM kn_economy_balances WHERE uuid=? AND currency=?").use {
            it.setString(1, uuid.toString()); it.setString(2, currency)
            it.executeQuery().use { rs -> if (rs.next()) rs.getBigDecimal(1).toDouble() else initial }
        }
    }

    fun setBalance(uuid: UUID, name: String, currency: String, amount: Double, reason: String): Double = synchronized(lock) {
        val c = conn()
        val oldAuto = c.autoCommit
        c.autoCommit = false
        try {
            c.prepareStatement("INSERT INTO kn_economy_balances (uuid,currency,player_name,balance) VALUES (?,?,?,?) ON DUPLICATE KEY UPDATE player_name=VALUES(player_name), balance=VALUES(balance)").use {
                it.setString(1, uuid.toString()); it.setString(2, currency); it.setString(3, name.take(16)); it.setDouble(4, amount); it.executeUpdate()
            }
            log(c, uuid, currency, amount, amount, reason)
            c.commit()
            amount
        } catch (ex: SQLException) {
            c.rollback(); throw ex
        } finally { c.autoCommit = oldAuto }
    }

    fun change(uuid: UUID, name: String, currency: String, delta: Double, reason: String): Double = synchronized(lock) {
        val c = conn()
        val oldAuto = c.autoCommit
        c.autoCommit = false
        try {
            c.prepareStatement("INSERT IGNORE INTO kn_economy_balances (uuid,currency,player_name,balance) VALUES (?,?,?,0)").use {
                it.setString(1, uuid.toString()); it.setString(2, currency); it.setString(3, name.take(16)); it.executeUpdate()
            }
            c.prepareStatement("SELECT balance FROM kn_economy_balances WHERE uuid=? AND currency=? FOR UPDATE").use { st ->
                st.setString(1, uuid.toString()); st.setString(2, currency)
                st.executeQuery().use { rs ->
                    rs.next()
                    val old = rs.getBigDecimal(1).toDouble()
                    val next = old + delta
                    if (next < -0.0000001) throw InsufficientBalanceException(old)
                    c.prepareStatement("UPDATE kn_economy_balances SET player_name=?,balance=? WHERE uuid=? AND currency=?").use { up ->
                        up.setString(1, name.take(16)); up.setDouble(2, next.coerceAtLeast(0.0)); up.setString(3, uuid.toString()); up.setString(4, currency); up.executeUpdate()
                    }
                    log(c, uuid, currency, delta, next.coerceAtLeast(0.0), reason)
                    c.commit()
                    next.coerceAtLeast(0.0)
                }
            }
        } catch (ex: Exception) {
            c.rollback(); throw ex
        } finally { c.autoCommit = oldAuto }
    }

    fun transfer(from: UUID, fromName: String, to: UUID, toName: String, currency: String, amount: Double, receipt: String? = null): Pair<Double, Double> = synchronized(lock) {
        val c = conn()
        if (receipt != null) c.createStatement().use {
            it.executeUpdate("CREATE TABLE IF NOT EXISTS kn_economy_plot_payments (id VARCHAR(36) PRIMARY KEY) ENGINE=InnoDB")
        }
        val oldAuto = c.autoCommit
        c.autoCommit = false
        try {
            if (receipt != null) {
                val inserted = c.prepareStatement("INSERT IGNORE INTO kn_economy_plot_payments (id) VALUES (?)").use {
                    it.setString(1, receipt)
                    it.executeUpdate()
                }
                if (inserted == 0) {
                    c.commit()
                    return@synchronized 0.0 to 0.0
                }
            }
            listOf(from to fromName, to to toName).forEach { (uuid, name) ->
                c.prepareStatement("INSERT IGNORE INTO kn_economy_balances (uuid,currency,player_name,balance) VALUES (?,?,?,0)").use {
                    it.setString(1, uuid.toString()); it.setString(2, currency); it.setString(3, name.take(16)); it.executeUpdate()
                }
            }
            val ordered = listOf(from, to).sortedBy(UUID::toString)
            val current = mutableMapOf<UUID, Double>()
            ordered.forEach { uuid ->
                c.prepareStatement("SELECT balance FROM kn_economy_balances WHERE uuid=? AND currency=? FOR UPDATE").use { st ->
                    st.setString(1, uuid.toString()); st.setString(2, currency)
                    st.executeQuery().use { rs -> rs.next(); current[uuid] = rs.getBigDecimal(1).toDouble() }
                }
            }
            val fromBalance = current.getValue(from)
            val toBalance = current.getValue(to)
            if (fromBalance < amount) throw InsufficientBalanceException(fromBalance)
            val newFrom = fromBalance - amount
            val newTo = toBalance + amount
            listOf(Triple(from, fromName, newFrom), Triple(to, toName, newTo)).forEach { (uuid, name, balance) ->
                c.prepareStatement("UPDATE kn_economy_balances SET player_name=?,balance=? WHERE uuid=? AND currency=?").use {
                    it.setString(1, name.take(16)); it.setDouble(2, balance); it.setString(3, uuid.toString()); it.setString(4, currency); it.executeUpdate()
                }
            }
            log(c, from, currency, -amount, newFrom, "transfer_out")
            log(c, to, currency, amount, newTo, "transfer_in")
            c.commit()
            newFrom to newTo
        } catch (ex: Exception) {
            c.rollback(); throw ex
        } finally { c.autoCommit = oldAuto }
    }

    fun top(currency: String, limit: Int, offset: Int): List<BalanceEntry> = synchronized(lock) {
        conn().prepareStatement("""
            SELECT target.uuid, target.player_name, target.balance
            FROM kn_economy_balances target
            WHERE target.currency = ? AND ${uniqueNickname("target")}
            ORDER BY target.balance DESC, LOWER(target.player_name) ASC, target.uuid ASC
            LIMIT ? OFFSET ?
        """.trimIndent()).use { st ->
            st.setString(1, currency); st.setInt(2, limit); st.setInt(3, offset)
            st.executeQuery().use { rs -> buildList { while (rs.next()) add(BalanceEntry(UUID.fromString(rs.getString("uuid")), rs.getString("player_name"), rs.getBigDecimal("balance").toDouble())) } }
        }
    }

    /** One-based position using the same balance/name ordering as the /<currency> top menu. */
    fun rank(uuid: UUID, currency: String): Int = synchronized(lock) {
        conn().prepareStatement(
            """
            SELECT COUNT(*) + 1 FROM kn_economy_balances target
            JOIN kn_economy_balances player ON player.uuid = ? AND player.currency = ?
            JOIN kn_economy_balances best ON best.currency = player.currency
                AND LOWER(best.player_name) = LOWER(player.player_name)
            WHERE target.currency = ? AND ${uniqueNickname("target")} AND ${uniqueNickname("best")}
              AND (target.balance > best.balance OR
                   (target.balance = best.balance AND LOWER(target.player_name) < LOWER(best.player_name)))
            """.trimIndent()
        ).use { st ->
            st.setString(1, uuid.toString()); st.setString(2, currency); st.setString(3, currency)
            st.executeQuery().use { rs -> if (rs.next()) rs.getInt(1) else 1 }
        }
    }

    /** Keep the richest row for a nickname. UUID breaks ties without altering either account. */
    private fun uniqueNickname(alias: String): String = """
        NOT EXISTS (
            SELECT 1 FROM kn_economy_balances duplicate
            WHERE duplicate.currency = $alias.currency
              AND LOWER(duplicate.player_name) = LOWER($alias.player_name)
              AND (duplicate.balance > $alias.balance OR
                   (duplicate.balance = $alias.balance AND duplicate.uuid < $alias.uuid))
        )
    """.trimIndent()

    private fun log(c: Connection, uuid: UUID, currency: String, delta: Double, balance: Double, reason: String) {
        c.prepareStatement("INSERT INTO kn_economy_transactions (uuid,currency,amount,balance_after,reason) VALUES (?,?,?,?,?)").use {
            it.setString(1, uuid.toString()); it.setString(2, currency); it.setDouble(3, delta); it.setDouble(4, balance); it.setString(5, reason.take(64)); it.executeUpdate()
        }
    }

    private fun conn(): Connection = connection?.takeUnless { it.isClosed } ?: throw SQLException("MySQL connection is unavailable")

    override fun close() { synchronized(lock) { runCatching { connection?.close() }; connection = null } }
}

internal class InsufficientBalanceException(val currentBalance: Double) : RuntimeException()

