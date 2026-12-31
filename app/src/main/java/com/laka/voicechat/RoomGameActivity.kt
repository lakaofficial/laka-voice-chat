package com.laka.voicechat

import android.app.Activity
import android.os.Bundle
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Color
import android.graphics.RectF
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.*
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import kotlin.math.*

class RoomGameActivity : Activity() {
    private val db by lazy { FirebaseFirestore.getInstance() }
    private val uid get() = FirebaseAuth.getInstance().currentUser?.uid.orEmpty()
    private lateinit var roomId: String
    private lateinit var root: LinearLayout
    private lateinit var status: TextView
    private lateinit var boardArea: FrameLayout
    private var gameListener: ListenerRegistration? = null
    private var gameType = ""
    private var players = listOf<String>()
    private var turnUid = ""
    private var dice = 0
    private var ludoPositions = mutableMapOf<String, List<Long>>()
    private var carromCoins = mutableListOf<Map<String, Any>>()
    private var carromScores = mutableMapOf<String, Long>()
    private var striker = mapOf<String, Any>("x" to 0.5, "y" to 0.82)
    private var joinRequested = false
    private val colors = listOf(0xFFE84B63.toInt(), 0xFF36B878.toInt(), 0xFFFFC247.toInt(), 0xFF4D8DFF.toInt())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        roomId = intent.getStringExtra("roomId").orEmpty()
        if (roomId.isBlank() || uid.isBlank()) { finish(); return }
        buildShell()
        showPicker()
        listen()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun gameRef() = db.collection("rooms").document(roomId).collection("games").document("current")

    private fun buildShell() {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(22), dp(16), dp(16))
            setBackgroundColor(0xFF0B071C.toInt())
        }
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(TextView(this).apply {
            text = "LAKA GAMES"
            textSize = 22f
            setTextColor(0xFFFFD76A.toInt())
            setTypeface(null, android.graphics.Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(Button(this).apply { text = "Close"; setOnClickListener { finish() } })
        root.addView(header)
        status = TextView(this).apply {
            text = "Choose Carrom or Ludo"
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(12))
        }
        root.addView(status)
        boardArea = FrameLayout(this)
        root.addView(boardArea, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    private fun showPicker() {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        panel.addView(gameButton("🎲  LUDO", "2–4 players") { chooseGame("LUDO") })
        panel.addView(gameButton("⭕  CARROM", "2–4 players") { chooseGame("CARROM") })
        boardArea.removeAllViews()
        boardArea.addView(panel, FrameLayout.LayoutParams(-1, -1))
    }

    private fun gameButton(title: String, sub: String, action: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(18), dp(20), dp(18), dp(20))
        background = android.graphics.drawable.GradientDrawable().apply {
            setColor(0xFF211536.toInt()); cornerRadius = dp(18).toFloat()
            setStroke(dp(1), 0xFF9A69D5.toInt())
        }
        addView(TextView(this@RoomGameActivity).apply {
            text = title; textSize = 23f; gravity = Gravity.CENTER
            setTextColor(Color.WHITE); setTypeface(null, android.graphics.Typeface.BOLD)
        })
        addView(TextView(this@RoomGameActivity).apply {
            text = sub; textSize = 12f; gravity = Gravity.CENTER
            setTextColor(0xFFCCBDE8.toInt())
        })
        setOnClickListener { action() }
        val lp = LinearLayout.LayoutParams(-1, dp(105)); lp.setMargins(0, dp(10), 0, dp(10))
        layoutParams = lp
    }

    private fun chooseGame(type: String) {
        val initial = if (type == "LUDO") mapOf<String, Any>() else mapOf<String, Any>()
        val coins = if (type == "CARROM") listOf(
            mapOf("x" to 0.50, "y" to 0.50, "p" to 0),
            mapOf("x" to 0.43, "y" to 0.50, "p" to 1),
            mapOf("x" to 0.57, "y" to 0.50, "p" to 2),
            mapOf("x" to 0.50, "y" to 0.43, "p" to 3),
            mapOf("x" to 0.50, "y" to 0.57, "p" to 4),
            mapOf("x" to 0.38, "y" to 0.50, "p" to 5),
            mapOf("x" to 0.62, "y" to 0.50, "p" to 6)
        ) else emptyList()
        gameRef().get().addOnSuccessListener { snap ->
            val existingType = snap.getString("type")
            if (existingType == type) {
                joinGame()
            } else {
                val state = hashMapOf<String, Any>(
                    "type" to type, "players" to listOf(uid), "turnUid" to uid,
                    "dice" to 0, "ludoPositions" to initial,
                    "coins" to coins, "scores" to mapOf(uid to 0),
                    "striker" to mapOf("x" to 0.5, "y" to 0.82),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                gameRef().set(state).addOnSuccessListener { listen() }
                    .addOnFailureListener { toast("Could not start game: ${it.localizedMessage}") }
            }
        }.addOnFailureListener { toast("Could not open game.") }
    }

    private fun joinGame() {
        if (joinRequested) return
        joinRequested = true
        db.runTransaction { transaction ->
            val snap = transaction.get(gameRef())
            val currentPlayers = (snap.get("players") as? List<*>)?.filterIsInstance<String>() ?: emptyList()
            if (uid in currentPlayers) return@runTransaction true
            if (currentPlayers.size >= 4) throw IllegalStateException("This game already has 4 players.")
            transaction.update(gameRef(), mapOf(
                "players" to FieldValue.arrayUnion(uid),
                "updatedAt" to FieldValue.serverTimestamp()
            ))
            true
        }.addOnSuccessListener { renderGame() }
            .addOnFailureListener {
                joinRequested = false
                toast(it.localizedMessage ?: "Could not join this game.")
            }
    }

    private fun listen() {
        gameListener?.remove()
        gameListener = gameRef().addSnapshotListener { snap, error ->
            if (error != null || snap == null || !snap.exists()) return@addSnapshotListener
            gameType = snap.getString("type").orEmpty()
            players = (snap.get("players") as? List<*>)?.filterIsInstance<String>() ?: emptyList()
            if (uid !in players && !joinRequested) joinGame()
            turnUid = snap.getString("turnUid").orEmpty()
            dice = (snap.getLong("dice") ?: 0L).toInt()
            ludoPositions = (snap.get("ludoPositions") as? Map<*, *>)?.entries
                ?.associate { it.key.toString() to ((it.value as? List<*>)?.mapNotNull { n -> (n as? Number)?.toLong() } ?: listOf(-1L, -1L, -1L, -1L)) }
                ?.toMutableMap() ?: mutableMapOf()
            carromCoins = (snap.get("coins") as? List<*>)?.mapNotNull { it as? Map<String, Any> }?.toMutableList() ?: mutableListOf()
            carromScores = (snap.get("scores") as? Map<*, *>)?.entries
                ?.associate { it.key.toString() to ((it.value as? Number)?.toLong() ?: 0L) }?.toMutableMap() ?: mutableMapOf()
            striker = snap.get("striker") as? Map<String, Any> ?: striker
            renderGame()
        }
    }

    private fun renderGame() {
        if (gameType.isBlank()) { showPicker(); return }
        status.text = "${gameType}  •  ${players.size}/4 players  •  ${if (turnUid == uid) "Your turn" else "Waiting for opponent"}"
        boardArea.removeAllViews()
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        if (gameType == "LUDO") {
            val board = LudoBoard()
            content.addView(board, LinearLayout.LayoutParams(-1, 0, 1f))
            val diceText = TextView(this).apply {
                text = if (dice == 0) "Dice: —" else "Dice: $dice"
                textSize = 20f; gravity = Gravity.CENTER; setTextColor(0xFFFFD76A.toInt())
            }
            content.addView(diceText)
            val roll = Button(this).apply {
                text = "🎲 Roll Dice"
                isEnabled = turnUid == uid && players.size >= 2
                setOnClickListener { rollDice() }
            }
            content.addView(roll)
            val moves = LinearLayout(this).apply { gravity = Gravity.CENTER }
            (0..3).forEach { token ->
                moves.addView(Button(this).apply {
                    text = "Move ${token + 1}"
                    isEnabled = turnUid == uid && dice > 0 && canMove(token)
                    setOnClickListener { moveToken(token) }
                }, LinearLayout.LayoutParams(0, dp(48), 1f))
            }
            content.addView(moves)
            content.addView(TextView(this).apply {
                text = players.mapIndexed { i, p -> "P${i + 1}: ${ludoPositions[p]?.count { it >= 52 } ?: 0}/4 home" }.joinToString("   ")
                setTextColor(Color.WHITE); gravity = Gravity.CENTER; textSize = 12f
            })
        } else {
            content.addView(TextView(this).apply {
                text = "Swipe from the striker toward a coin to shoot"
                setTextColor(0xFFCCBDE8.toInt()); gravity = Gravity.CENTER
            })
            content.addView(CarromBoard(), LinearLayout.LayoutParams(-1, 0, 1f))
            content.addView(TextView(this).apply {
                text = players.mapIndexed { i, p -> "P${i + 1}: ${carromScores[p] ?: 0}" }.joinToString("     ")
                setTextColor(0xFFFFD76A.toInt()); textSize = 16f; gravity = Gravity.CENTER
            })
            content.addView(Button(this).apply {
                text = "Pass Turn"
                isEnabled = turnUid == uid
                setOnClickListener { nextTurn() }
            })
        }
        val bottom = Button(this).apply { text = "Back to game list"; setOnClickListener { showPicker() } }
        content.addView(bottom)
        boardArea.addView(content, FrameLayout.LayoutParams(-1, -1))
    }

    private fun canMove(token: Int): Boolean {
        val pos = ludoPositions[uid] ?: listOf(-1L, -1L, -1L, -1L)
        val p = pos.getOrNull(token) ?: -1L
        return (p == -1L && dice == 6) || (p in 0L..51L && p + dice <= 57L)
    }

    private fun rollDice() {
        if (turnUid != uid || players.size < 2) return
        val value = (1..6).random()
        gameRef().update(mapOf("dice" to value, "updatedAt" to FieldValue.serverTimestamp()))
            .addOnFailureListener { toast("Dice roll failed.") }
    }

    private fun moveToken(token: Int) {
        if (!canMove(token)) return
        val pos = (ludoPositions[uid] ?: listOf(-1L, -1L, -1L, -1L)).toMutableList()
        val old = pos[token]
        pos[token] = if (old == -1L) 0L else old + dice
        val all = ludoPositions.toMutableMap()
        all[uid] = pos
        val next = if (dice == 6) uid else nextPlayer()
        gameRef().update(mapOf(
            "ludoPositions" to all, "dice" to 0, "turnUid" to next,
            "updatedAt" to FieldValue.serverTimestamp()
        )).addOnFailureListener { toast("Move failed.") }
    }

    private fun nextPlayer(): String {
        if (players.isEmpty()) return uid
        val index = players.indexOf(turnUid).coerceAtLeast(0)
        return players[(index + 1) % players.size]
    }

    private fun nextTurn() {
        if (turnUid != uid) return
        gameRef().update(mapOf("turnUid" to nextPlayer(), "updatedAt" to FieldValue.serverTimestamp()))
    }

    private fun shootCarrom(startX: Float, startY: Float, endX: Float, endY: Float) {
        if (turnUid != uid) return
        val sx = (striker["x"] as? Number)?.toDouble() ?: 0.5
        val sy = (striker["y"] as? Number)?.toDouble() ?: 0.82
        val dx = (startX - endX) / 700.0
        val dy = (startY - endY) / 700.0
        val coins = carromCoins.map { it.toMutableMap() }.toMutableList()
        var score = 0L
        val target = coins.minByOrNull { c ->
            val x = (c["x"] as? Number)?.toDouble() ?: 0.5
            val y = (c["y"] as? Number)?.toDouble() ?: 0.5
            hypot(x - (sx + dx), y - (sy + dy))
        }
        if (target != null) {
            val tx = (target["x"] as? Number)?.toDouble() ?: 0.5
            val ty = (target["y"] as? Number)?.toDouble() ?: 0.5
            val nx = (tx + dx * 1.8).coerceIn(0.08, 0.92)
            val ny = (ty + dy * 1.8).coerceIn(0.08, 0.92)
            val pocketed = (nx < 0.13 || nx > 0.87) && (ny < 0.13 || ny > 0.87)
            if (pocketed) { coins.remove(target); score = 1 }
            else { target["x"] = nx; target["y"] = ny }
        }
        val scores = carromScores.toMutableMap()
        scores[uid] = (scores[uid] ?: 0L) + score
        gameRef().update(mapOf(
            "coins" to coins, "scores" to scores,
            "striker" to mapOf("x" to sx, "y" to sy),
            "turnUid" to nextPlayer(), "updatedAt" to FieldValue.serverTimestamp()
        )).addOnFailureListener { toast("Shot failed.") }
    }

    private inner class LudoBoard : View(this@RoomGameActivity) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val side = min(width, height).toFloat()
            val left = (width - side) / 2f
            val top = (height - side) / 2f
            val cell = side / 15f
            canvas.drawColor(0xFF140D25.toInt())
            val bases = listOf(0xFFE84B63.toInt(), 0xFF36B878.toInt(), 0xFFFFC247.toInt(), 0xFF4D8DFF.toInt())
            val rects = listOf(0 to 0, 9 to 0, 0 to 9, 9 to 9)
            rects.forEachIndexed { i, pair ->
                paint.color = bases[i]; canvas.drawRect(left + pair.first*cell, top + pair.second*cell, left + (pair.first+6)*cell, top + (pair.second+6)*cell, paint)
                paint.color = Color.WHITE
                canvas.drawRoundRect(RectF(left+(pair.first+1)*cell, top+(pair.second+1)*cell, left+(pair.first+5)*cell, top+(pair.second+5)*cell), cell, cell, paint)
            }
            paint.color = 0xFFBBA8D7.toInt()
            for (i in 0..14) for (j in 0..14) {
                if ((i in 6..8) || (j in 6..8)) {
                    paint.style = Paint.Style.STROKE; paint.strokeWidth = 1f
                    canvas.drawRect(left+i*cell, top+j*cell, left+(i+1)*cell, top+(j+1)*cell, paint)
                    paint.style = Paint.Style.FILL
                }
            }
            players.forEachIndexed { index, player ->
                val positions = ludoPositions[player] ?: listOf(-1L,-1L,-1L,-1L)
                positions.forEachIndexed { token, progress ->
                    val (x,y) = if (progress < 0) {
                        val base = rects[index % 4]
                        Pair(base.first + 1.7 + (token%2)*2.2, base.second + 1.7 + (token/2)*2.2)
                    } else {
                        val path = listOf(
                            6 to 1,6 to 2,6 to 3,6 to 4,6 to 5,5 to 6,4 to 6,3 to 6,2 to 6,1 to 6,0 to 6,0 to 7,0 to 8,
                            1 to 8,2 to 8,3 to 8,4 to 8,5 to 8,6 to 9,6 to 10,6 to 11,6 to 12,6 to 13,6 to 14,7 to 14,8 to 14,
                            8 to 13,8 to 12,8 to 11,8 to 10,8 to 9,9 to 8,10 to 8,11 to 8,12 to 8,13 to 8,14 to 8,14 to 7,14 to 6,
                            13 to 6,12 to 6,11 to 6,10 to 6,9 to 6,8 to 5,8 to 4,8 to 3,8 to 2,8 to 1,8 to 0,7 to 0,6 to 0
                        )
                        val c = path[(progress.toInt() + index*13) % path.size]
                        Pair(c.first.toDouble(), c.second.toDouble())
                    }
                    paint.color = bases[index % 4]
                    canvas.drawCircle(left+(x+0.5).toFloat()*cell, top+(y+0.5).toFloat()*cell, cell*0.28f, paint)
                    paint.color = Color.WHITE; paint.textSize = cell*0.25f
                    canvas.drawText("${token+1}", left+(x+0.42).toFloat()*cell, top+(y+0.58).toFloat()*cell, paint)
                }
            }
        }
    }

    private inner class CarromBoard : View(this@RoomGameActivity) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var downX = 0f; private var downY = 0f; private var upX = 0f; private var upY = 0f
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val side = min(width, height).toFloat()
            val l = (width-side)/2f; val t = (height-side)/2f
            canvas.drawColor(0xFF140D25.toInt())
            paint.color = 0xFFB9824C.toInt()
            canvas.drawRoundRect(RectF(l+dp(8),t+dp(8),l+side-dp(8),t+side-dp(8)),dp(18).toFloat(),dp(18).toFloat(),paint)
            paint.color = 0xFFFFE3B2.toInt()
            canvas.drawRoundRect(RectF(l+dp(24),t+dp(24),l+side-dp(24),t+side-dp(24)),dp(8).toFloat(),dp(8).toFloat(),paint)
            paint.color = 0xFF25172B.toInt()
            val pocket = dp(18).toFloat()
            listOf(l+dp(25) to t+dp(25), l+side-dp(25) to t+dp(25), l+dp(25) to t+side-dp(25), l+side-dp(25) to t+side-dp(25)).forEach { canvas.drawCircle(it.first,it.second,pocket,paint) }
            val cx=l+side/2; val cy=t+side/2
            paint.color=0xFF9B4B64.toInt(); canvas.drawCircle(cx,cy,side*.07f,paint)
            carromCoins.forEachIndexed { i,c ->
                val x=l+((c["x"] as? Number)?.toFloat() ?: .5f)*side
                val y=t+((c["y"] as? Number)?.toFloat() ?: .5f)*side
                paint.color=if(i==0) 0xFFB82C4A.toInt() else if(i%2==0) 0xFF27212D.toInt() else 0xFFF7E8CF.toInt()
                canvas.drawCircle(x,y,side*.025f,paint)
            }
            val sx=l+((striker["x"] as? Number)?.toFloat() ?: .5f)*side
            val sy=t+((striker["y"] as? Number)?.toFloat() ?: .82f)*side
            paint.color=0xFF6A42B5.toInt(); canvas.drawCircle(sx,sy,side*.04f,paint)
            paint.color=Color.WHITE; paint.textSize=dp(12).toFloat()
            canvas.drawText("Drag back and release to shoot",l+dp(30),t+side-dp(12),paint)
        }
        override fun onTouchEvent(event: MotionEvent): Boolean {
            val side=min(width,height).toFloat(); val l=(width-side)/2f; val t=(height-side)/2f
            when(event.action) {
                MotionEvent.ACTION_DOWN -> { downX=event.x; downY=event.y; return true }
                MotionEvent.ACTION_UP -> {
                    upX=event.x; upY=event.y
                    val sx=l+((striker["x"] as? Number)?.toFloat() ?: .5f)*side
                    val sy=t+((striker["y"] as? Number)?.toFloat() ?: .82f)*side
                    if (hypot(downX-sx,downY-sy)<side*.25f) {
                        shootCarrom(downX,downY,upX,upY)
                    } else toast("Touch the purple striker first.")
                    return true
                }
            }
            return true
        }
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    override fun onDestroy() { gameListener?.remove(); super.onDestroy() }
}
