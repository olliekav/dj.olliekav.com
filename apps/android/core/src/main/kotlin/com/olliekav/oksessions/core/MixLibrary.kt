package com.olliekav.oksessions.core

/** Which end of the list comes first. */
enum class Order(val title: String) {
    Newest("Latest first"),
    Oldest("Oldest first");

    val toggled: Order get() = if (this == Newest) Oldest else Newest
}

/** Latest or oldest first, by session number. */
fun sorted(mixes: List<Mix>, order: Order): List<Mix> =
    if (order == Order.Newest) mixes.sortedByDescending { it.number } else mixes.sortedBy { it.number }

/** Matches "#12" or "12" to the session number, otherwise title and genre; in [order] (#1 first by default). */
fun search(mixes: List<Mix>, query: String, order: Order = Order.Oldest): List<Mix> {
    val inOrder = sorted(mixes, order)
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return inOrder
    val digits = trimmed.removePrefix("#")
    digits.toIntOrNull()?.let { number ->
        return inOrder.filter { it.number.toString().startsWith(number.toString()) }
    }
    return inOrder.filter {
        it.title.contains(trimmed, ignoreCase = true) || it.genre?.contains(trimmed, ignoreCase = true) == true
    }
}
