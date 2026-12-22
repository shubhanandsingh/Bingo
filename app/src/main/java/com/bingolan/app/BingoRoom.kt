package com.bingolan.app

import io.ktor.websocket.WebSocketSession
import io.ktor.websocket.send
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.util.LinkedHashMap

data class Player(
    val id: String,
    var name: String,
    var color: String,
    var board: List<Int> = emptyList(),
    var ready: Boolean = false,
    var spectator: Boolean = false,
    var completedLines: List<List<Int>> = emptyList(),
    var wins: Int = 0,
    var streak: Int = 0
)

data class WinnerInfo(val id: String, val name: String, val color: String)

data class LastCalled(
    val number: Int,
    val byId: String,
    val byName: String,
    val byColor: String
)

class BingoRoom {
    companion object {
        val ALLOWED_GRID_SIZES = setOf(5, 6)

        private fun getWinLines(gridSize: Int): List<List<Int>> {
            val lines = mutableListOf<List<Int>>()
            // Rows
            for (r in 0 until gridSize) {
                lines.add((0 until gridSize).map { c -> r * gridSize + c })
            }
            // Columns
            for (c in 0 until gridSize) {
                lines.add((0 until gridSize).map { r -> r * gridSize + c })
            }
            // Diagonals
            lines.add((0 until gridSize).map { i -> i * gridSize + i })
            lines.add((0 until gridSize).map { i -> i * gridSize + (gridSize - 1 - i) })
            return lines
        }

        private val WIN_LINES_BY_SIZE = ALLOWED_GRID_SIZES.associateWith { getWinLines(it) }

        fun computeCompletedLines(
            board: List<Int>,
            calledSet: Set<Int>,
            gridSize: Int
        ): List<List<Int>> {
            val expectedLen = gridSize * gridSize
            if (board.size != expectedLen) return emptyList()
            val winLines = WIN_LINES_BY_SIZE[gridSize] ?: return emptyList()
            return winLines.filter { line -> line.all { idx -> board[idx] in calledSet } }
        }
    }

    private val mutex = Mutex()
    private val players = LinkedHashMap<String, Player>()
    private val sockets = LinkedHashMap<String, WebSocketSession>()

    private var gridSize = 5
    private var phase = "setup" // "setup" | "playing" | "finished"
    private val calledNumbers = mutableListOf<Int>()
    private var lastCalled: LastCalled? = null
    private val turnOrder = mutableListOf<String>()
    private var turnIndex = 0
    private var winners = listOf<WinnerInfo>()
    private var justStarted = false
    private var roundNumber = 1

    private fun activePlayers(): List<Player> = players.values.filter { !it.spectator }

    suspend fun addPlayer(pid: String, ws: WebSocketSession, name: String?, color: String?) {
        mutex.withLock {
            val cleanName = (name?.trim()?.take(16)).takeUnless { it.isNullOrEmpty() } ?: "Player"
            val cleanColor = (color?.take(16)).takeUnless { it.isNullOrEmpty() } ?: "#38bdf8"
            val isSpectator = phase != "setup"
            players[pid] = Player(
                id = pid,
                name = cleanName,
                color = cleanColor,
                spectator = isSpectator
            )
            sockets[pid] = ws
        }
    }

    suspend fun removePlayer(pid: String): Boolean {
        return mutex.withLock {
            if (!players.containsKey(pid) && !sockets.containsKey(pid)) return false
            removePlayerLocked(pid)
            true
        }
    }

    private fun removePlayerLocked(pid: String) {
        players.remove(pid)
        sockets.remove(pid)

        val idx = turnOrder.indexOf(pid)
        if (idx >= 0) {
            turnOrder.removeAt(idx)
            if (turnOrder.isNotEmpty()) {
                if (idx < turnIndex) turnIndex -= 1
                turnIndex %= turnOrder.size
            } else {
                turnIndex = 0
            }
        }

        val active = activePlayers()
        if (phase == "playing" && active.size < 2) {
            if (active.size == 1) {
                val p = active[0]
                p.wins += 1
                p.streak += 1
                phase = "finished"
                winners = listOf(WinnerInfo(p.id, p.name, p.color))
            } else {
                resetRoomLocked(resetScores = true)
            }
        } else if (players.isEmpty()) {
            resetRoomLocked(resetScores = true)
        } else if (phase == "setup") {
            checkStartLocked()
        }
    }

    suspend fun setGridSize(pid: String, size: Int?): Boolean {
        return mutex.withLock {
            if (phase != "setup" || !players.containsKey(pid)) return false
            if (players[pid]?.spectator == true) return false
            if (size == null || size !in ALLOWED_GRID_SIZES || size == gridSize) return false

            gridSize = size
            for (p in players.values) {
                p.board = emptyList()
                p.ready = false
                p.completedLines = emptyList()
            }
            true
        }
    }

    suspend fun setReady(pid: String, board: List<Int>?) {
        mutex.withLock {
            if (phase != "setup") return
            val p = players[pid] ?: return
            if (p.spectator || board == null) return

            val total = gridSize * gridSize
            if (board.size == total && board.toSet() == (1..total).toSet()) {
                p.board = board
                p.ready = true
                checkStartLocked()
            }
        }
    }

    suspend fun setUnready(pid: String) {
        mutex.withLock {
            if (phase != "setup") return
            players[pid]?.ready = false
        }
    }

    private fun checkStartLocked() {
        val active = activePlayers()
        if (active.size >= 2 && active.all { it.ready }) {
            phase = "playing"
            calledNumbers.clear()
            lastCalled = null
            winners = emptyList()
            turnOrder.clear()
            turnOrder.addAll(active.map { it.id }.shuffled())
            turnIndex = 0
            justStarted = true
            for (p in active) {
                p.completedLines = emptyList()
            }
        }
    }

    suspend fun pickNumber(pid: String, num: Int?): Boolean {
        return mutex.withLock {
            if (phase != "playing" || turnOrder.isEmpty()) return false
            if (turnOrder[turnIndex] != pid) return false
            val total = gridSize * gridSize
            if (num == null || num < 1 || num > total) return false
            if (num in calledNumbers) return false

            justStarted = false
            calledNumbers.add(num)
            val caller = players[pid] ?: return false
            lastCalled = LastCalled(num, pid, caller.name, caller.color)

            val calledSet = calledNumbers.toSet()
            val newWinners = mutableListOf<WinnerInfo>()
            for (p in activePlayers()) {
                p.completedLines = computeCompletedLines(p.board, calledSet, gridSize)
                if (p.completedLines.size >= gridSize) {
                    newWinners.add(WinnerInfo(p.id, p.name, p.color))
                }
            }

            if (newWinners.isNotEmpty()) {
                val callerWin = newWinners.filter { it.id == pid }
                phase = "finished"
                winners = if (callerWin.isNotEmpty()) callerWin else newWinners
                val winnerIds = winners.map { it.id }.toSet()
                for (p in activePlayers()) {
                    if (p.id in winnerIds) {
                        p.wins += 1
                        p.streak += 1
                    } else {
                        p.streak = 0
                    }
                }
            } else {
                turnIndex = (turnIndex + 1) % turnOrder.size
            }
            true
        }
    }

    suspend fun newRoundIfFinished(): Boolean {
        return mutex.withLock {
            if (phase != "finished") return false
            resetRoomLocked(resetScores = false)
            true
        }
    }

    private fun resetRoomLocked(resetScores: Boolean) {
        val wasFinished = phase == "finished"
        phase = "setup"
        calledNumbers.clear()
        lastCalled = null
        turnOrder.clear()
        turnIndex = 0
        winners = emptyList()
        justStarted = false
        if (resetScores) {
            roundNumber = 1
        } else if (wasFinished) {
            roundNumber += 1
        }
        for (p in players.values) {
            p.board = emptyList()
            p.ready = false
            p.spectator = false
            p.completedLines = emptyList()
            if (resetScores) {
                p.wins = 0
                p.streak = 0
            }
        }
    }

    private fun buildStateJsonLocked(targetPid: String): String {
        val currentTurnId = if (phase == "playing" && turnOrder.isNotEmpty()) {
            turnOrder[turnIndex]
        } else {
            null
        }
        val me = players[targetPid]

        val playersArr = JSONArray()
        for (p in players.values) {
            playersArr.put(JSONObject().apply {
                put("id", p.id)
                put("name", p.name)
                put("color", p.color)
                put("ready", p.ready)
                put("spectator", p.spectator)
                put("bingo_count", minOf(gridSize, p.completedLines.size))
                put("wins", p.wins)
                put("streak", p.streak)
            })
        }

        val calledArr = JSONArray()
        calledNumbers.forEach { calledArr.put(it) }

        val winnersArr = JSONArray()
        winners.forEach { w ->
            winnersArr.put(JSONObject().apply {
                put("id", w.id)
                put("name", w.name)
                put("color", w.color)
            })
        }

        val myLinesArr = JSONArray()
        me?.completedLines?.forEach { line ->
            val lineArr = JSONArray()
            line.forEach { lineArr.put(it) }
            myLinesArr.put(lineArr)
        }

        val root = JSONObject().apply {
            put("type", "state")
            put("phase", phase)
            put("grid_size", gridSize)
            put("round_number", roundNumber)
            put("players", playersArr)
            put("called_numbers", calledArr)
            if (lastCalled != null) {
                put("last_called", JSONObject().apply {
                    put("number", lastCalled!!.number)
                    put("by_id", lastCalled!!.byId)
                    put("by_name", lastCalled!!.byName)
                    put("by_color", lastCalled!!.byColor)
                })
            } else {
                put("last_called", JSONObject.NULL)
            }
            put("current_turn_id", currentTurnId ?: JSONObject.NULL)
            put("winners", winnersArr)
            put("just_started", justStarted)
            put("my_completed_lines", myLinesArr)
            put("my_bingo_count", if (me != null) minOf(gridSize, me.completedLines.size) else 0)
            put("my_spectator", me?.spectator ?: false)
        }
        return root.toString()
    }

    suspend fun broadcast() {
        val payloads: List<Pair<String, Pair<WebSocketSession, String>>> = mutex.withLock {
            val list = sockets.entries.map { (pid, ws) ->
                pid to (ws to buildStateJsonLocked(pid))
            }
            justStarted = false
            list
        }

        val dead = mutableListOf<String>()
        for ((pid, pair) in payloads) {
            val (ws, jsonStr) = pair
            try {
                ws.send(jsonStr)
            } catch (_: Exception) {
                dead.add(pid)
            }
        }

        if (dead.isNotEmpty()) {
            mutex.withLock {
                dead.forEach { removePlayerLocked(it) }
            }
        }
    }
}
