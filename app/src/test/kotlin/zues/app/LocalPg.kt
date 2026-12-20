package zues.app

import java.sql.DriverManager

object LocalPg {
    fun url(name: String): String {
        val db = "it_" + name.lowercase()
        DriverManager.getConnection("jdbc:postgresql://localhost:55462/postgres", "postgres", "").use { c ->
            c.createStatement().use { s -> s.execute("DROP DATABASE IF EXISTS $db WITH (FORCE)"); s.execute("CREATE DATABASE $db") }
        }
        return "jdbc:postgresql://localhost:55462/$db?loggerLevel=OFF"
    }
}
