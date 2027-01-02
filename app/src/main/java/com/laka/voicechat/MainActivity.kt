package com.laka.voicechat

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.graphics.BitmapFactory
import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import android.util.Base64
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import java.net.URL
import android.view.Gravity
import android.widget.*
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.PhoneAuthOptions
import com.google.firebase.auth.PhoneAuthProvider
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.FieldValue
import com.google.firebase.Timestamp
import java.util.concurrent.TimeUnit
import java.net.HttpURLConnection
import org.json.JSONObject
import io.livekit.android.LiveKit
import io.livekit.android.room.Room as LiveKitRoom
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : Activity() {
    private lateinit var auth: FirebaseAuth
    private lateinit var phone: EditText
    private lateinit var otp: EditText
    private lateinit var status: TextView
    private var verificationId: String? = null
    private val yellow = 0xFFFFD400.toInt()
    private val dark = 0xFF151515.toInt()
    private val googleRequest = 701
    private val liveKitPermissionRequest = 811
    private val liveKitTokenServer = "https://laka-voice.mdmaniksarkar999.workers.dev"
    private val liveKitScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var liveKitRoom: LiveKitRoom? = null
    private var liveKitMicEnabled = false
    private var roomsListener: ListenerRegistration? = null
    private var seatListener: ListenerRegistration? = null
    private var roomMessagesListener: ListenerRegistration? = null
    private var currentScreen: String = "LOGIN"
    private var currentRoomId: String? = null
    private var pendingGroupImageRoomId: String? = null
    private var pendingGroupImageField: String? = null
    private val seatHeartbeatHandler = Handler(Looper.getMainLooper())
    private val seatHeartbeatIntervalMs = 30_000L
    private val staleSeatTimeoutMs = 120_000L
    private val seatHeartbeat = object : Runnable {
        override fun run() {
            val roomId = currentRoomId
            val uid = auth.currentUser?.uid
            if (currentScreen == "ROOM" && roomId != null && uid != null) {
                val seats = FirebaseFirestore.getInstance().collection("rooms").document(roomId).collection("seats")
                seats.whereEqualTo("occupiedBy", uid).get().addOnSuccessListener { snapshot ->
                    snapshot.documents.forEach { doc ->
                        doc.reference.update("lastActiveAt", FieldValue.serverTimestamp())
                    }
                }
                seatHeartbeatHandler.postDelayed(this, seatHeartbeatIntervalMs)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        auth = FirebaseAuth.getInstance()
        if (auth.currentUser != null) showHomeScreen() else showLoginScreen()
    }

    private fun baseLayout(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(28, 28, 28, 28)
        setBackgroundColor(dark)
    }

    private fun addHeading(root: LinearLayout) {
        root.addView(Space(this), LinearLayout.LayoutParams(1, 40))
        root.addView(TextView(this).apply {
            text = "LAKA VOICE CHAT"
            textSize = 29f
            setTextColor(yellow)
            gravity = Gravity.CENTER
            letterSpacing = 0.06f
        }, LinearLayout.LayoutParams(-1, -2))
    }

    private fun showLoginScreen() {
        currentScreen = "LOGIN"
        val root = baseLayout()
        addHeading(root)
        root.addView(TextView(this).apply {
            text = "Talk, connect, and stay close to your friends"
            textSize = 16f
            setTextColor(0xFFE0E0E0.toInt())
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 8 })
        root.addView(Space(this), LinearLayout.LayoutParams(1, 42))
        root.addView(TextView(this).apply {
            text = "Sign in"
            textSize = 20f
            setTextColor(-1)
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 14 })
        val google = Button(this).apply {
            text = "Continue with Google"
            setOnClickListener { googleLogin() }
        }
        root.addView(google, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 8 })
        phone = EditText(this).apply {
            hint = "Phone number (e.g. +966...)"
            setTextColor(-1)
            setHintTextColor(0xFFBBBBBB.toInt())
            inputType = 3
        }
        root.addView(phone, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 18 })
        root.addView(Button(this).apply {
            text = "Send OTP"
            setOnClickListener { sendOtp() }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 8 })
        otp = EditText(this).apply {
            hint = "6-digit verification code"
            setTextColor(-1)
            setHintTextColor(0xFFBBBBBB.toInt())
            inputType = 2
        }
        root.addView(otp, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 8 })
        root.addView(Button(this).apply {
            text = "Verify code and sign in"
            setOnClickListener { verifyOtp() }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 8 })
        status = TextView(this).apply {
            setTextColor(yellow)
            textSize = 14f
            gravity = Gravity.CENTER
        }
        root.addView(status, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 16 })
        setContentView(root)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun showHomeScreen() {
        if (currentScreen == "ROOM") disconnectLiveKitRoom()
        stopSeatHeartbeat()
        if (currentScreen == "ROOM") currentRoomId?.let { clearMyRoomSeats(it) }
        currentRoomId = null
        currentScreen = "HOME"
        roomsListener?.remove()
        seatListener?.remove()
        seatListener = null
        roomMessagesListener?.remove()
        roomMessagesListener = null
        val user = auth.currentUser
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF0B071C.toInt())
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(28), dp(16), dp(10))
        }
        header.addView(TextView(this).apply {
            text = "LAKA"
            textSize = 30f
            setTypeface(null, android.graphics.Typeface.BOLD_ITALIC)
            setTextColor(yellow)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(Button(this).apply {
            text = "Search"
            setOnClickListener { showSection("Search") }
        })
        page.addView(header)

        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(6), dp(8), dp(8))
        }
        listOf("Popular", "Following", "+").forEach { label ->
            tabs.addView(Button(this).apply {
                text = label
                setOnClickListener {
                    when (label) {
                        "Popular" -> showHomeScreen()
                        "Following" -> showSection("Following")
                        "+" -> showSection("Create Room")
                    }
                }
            }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(5) })
        }
        page.addView(tabs)

        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(90))
        }
        scroll.addView(content)
        content.addView(TextView(this).apply {
            text = "LAKA SPECIAL EVENTS\nDiscover Exciting Events\nJoin the fun with LAKA Community!"
            textSize = 19f
            setTextColor(-1)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(22), dp(18), dp(22))
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF6514A8.toInt(), 0xFF24104F.toInt())
            ).apply { cornerRadius = dp(18).toFloat() }
        }, LinearLayout.LayoutParams(-1, dp(142)).apply { bottomMargin = dp(14) })

        val shortcuts = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        listOf("💎\nWallet", "🎁\nCharm", "💑\nCouple").forEachIndexed { index, label ->
            shortcuts.addView(TextView(this).apply {
                text = label
                textSize = 17f
                gravity = Gravity.CENTER
                setTextColor(-1)
                setPadding(dp(5), dp(18), dp(5), dp(18))
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(listOf(0xFF38216C.toInt(), 0xFF087C50.toInt(), 0xFF76265F.toInt())[index])
                    cornerRadius = dp(14).toFloat()
                }
                setOnClickListener { showSection(label.substringAfter('\n').trim()) }
            }, LinearLayout.LayoutParams(0, dp(92), 1f).apply {
                marginEnd = if (index < 2) dp(8) else 0
            })
        }
        content.addView(shortcuts)
        content.addView(TextView(this).apply {
            text = "Popular Voice Rooms"
            textSize = 20f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(-1)
        }, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(22)
            bottomMargin = dp(10)
        })

        val rooms = GridLayout(this).apply { columnCount = 2; rowCount = GridLayout.UNDEFINED }
        content.addView(rooms)
        val empty = TextView(this).apply { text = "Loading voice rooms..."; textSize = 14f; gravity = Gravity.CENTER; setTextColor(0xFFCCBDE8.toInt()); setPadding(dp(12), dp(22), dp(12), dp(22)) }
        rooms.addView(empty, GridLayout.LayoutParams(GridLayout.spec(0, 1), GridLayout.spec(0, 2)).apply { width = -1; height = -2 })

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(8), dp(4), dp(8))
            setBackgroundColor(0xFF100A27.toInt())
        }
        listOf("⌂\nHome", "⌕\nDiscover", "✦\nEvent", "✉\nMessages", "◉\nMe").forEach { item ->
            bottom.addView(TextView(this).apply {
                text = item
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(if (item.endsWith("Home")) yellow else 0xFFD9C9F5.toInt())
                setPadding(dp(2), dp(6), dp(2), dp(6))
                setOnClickListener { showSection(item.substringAfter('\n').trim()) }
            }, LinearLayout.LayoutParams(0, dp(54), 1f))
        }

        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        page.addView(bottom)
        setContentView(page)

        roomsListener = FirebaseFirestore.getInstance().collection("rooms")
            .whereEqualTo("isOpen", true)
            .addSnapshotListener { snapshot, error ->
                rooms.removeAllViews()
                if (error != null) {
                    val message = TextView(this).apply { text = "Could not load rooms. Check your connection or Firestore permissions."; setTextColor(0xFFFFB4AB.toInt()); setPadding(dp(10), dp(16), dp(10), dp(16)) }
                    rooms.addView(message, GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(0, 2)).apply { width = -1; height = -2 })
                    return@addSnapshotListener
                }
                val documents = snapshot?.documents.orEmpty()
                if (documents.isEmpty()) {
                    val message = TextView(this).apply { text = "No voice rooms yet."; textSize = 14f; gravity = Gravity.CENTER; setTextColor(0xFFCCBDE8.toInt()); setPadding(dp(12), dp(22), dp(12), dp(22)) }
                    rooms.addView(message, GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(0, 2)).apply { width = -1; height = -2 })
                } else {
                    documents.forEach { document ->
                        val roomName = document.getString("name")?.takeIf { it.isNotBlank() } ?: "Voice Room"
                        val card = LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL
                            gravity = Gravity.CENTER
                            setPadding(dp(8), dp(12), dp(8), dp(12))
                            background = android.graphics.drawable.GradientDrawable().apply {
                                setColor(0xFF21163D.toInt())
                                cornerRadius = dp(16).toFloat()
                                setStroke(dp(1), 0xFF7136A8.toInt())
                            }
                            isClickable = true
                            isFocusable = true
                        }
                        val photoFrame = android.widget.FrameLayout(this).apply {
                            layoutParams = LinearLayout.LayoutParams(dp(110), dp(110)).apply { bottomMargin = dp(9) }
                        }
                        val photo = ImageView(this).apply {
                            scaleType = ImageView.ScaleType.CENTER_CROP
                            background = android.graphics.drawable.GradientDrawable().apply {
                                cornerRadius = 0f
                                setColor(0xFF38216C.toInt())
                                setStroke(dp(2), 0xFF9A62D0.toInt())
                            }
                            clipToOutline = true
                        }
                        val placeholder = TextView(this).apply {
                            text = roomName.take(1).uppercase()
                            textSize = 34f
                            gravity = Gravity.CENTER
                            setTextColor(-1)
                            background = android.graphics.drawable.GradientDrawable().apply {
                                cornerRadius = 0f
                                setColor(0xFF38216C.toInt())
                                setStroke(dp(2), 0xFF9A62D0.toInt())
                            }
                        }
                        photoFrame.addView(photo, android.widget.FrameLayout.LayoutParams(-1, -1))
                        photoFrame.addView(placeholder, android.widget.FrameLayout.LayoutParams(-1, -1))
                        card.addView(photoFrame)
                        val roomPhotoUrl = document.getString("photoURL").orEmpty()
                        if (roomPhotoUrl.isNotBlank()) loadSeatPhoto(photo, placeholder, roomPhotoUrl)
                        card.addView(TextView(this).apply {
                            text = roomName
                            textSize = 14f
                            gravity = Gravity.CENTER
                            setTextColor(-1)
                            maxLines = 2
                            ellipsize = android.text.TextUtils.TruncateAt.END
                        }, LinearLayout.LayoutParams(-1, dp(40)))
                        card.setOnClickListener { openVoiceRoom(document.id, roomName) }
                        val cell = GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED, 1f), GridLayout.spec(GridLayout.UNDEFINED, 1f)).apply {
                            width = 0
                            setMargins(dp(4), dp(4), dp(4), dp(6))
                        }
                        rooms.addView(card, cell)
                    }
                }
            }
    }

    private fun openVoiceRoom(roomId: String, fallbackName: String) {
        roomsListener?.remove()
        seatListener?.remove()
        seatListener = null
        roomMessagesListener?.remove()
        roomMessagesListener = null
        FirebaseFirestore.getInstance().collection("rooms").document(roomId).get()
            .addOnSuccessListener { snap ->
                if (!snap.exists() || snap.getBoolean("isOpen") != true) {
                    Toast.makeText(this, "This room is closed or no longer exists.", Toast.LENGTH_LONG).show()
                    showHomeScreen()
                    return@addOnSuccessListener
                }
                val data = snap.data ?: emptyMap<String, Any>()
                val roomName = (data["name"] as? String)?.takeIf { it.isNotBlank() } ?: fallbackName
                if (data["isPrivate"] == true) {
                    val pinInput = EditText(this).apply { hint = "Enter room PIN"; inputType = 2 }
                    android.app.AlertDialog.Builder(this).setTitle("Private Room").setView(pinInput)
                        .setNegativeButton("Cancel") { _, _ -> showHomeScreen() }
                        .setPositiveButton("Continue") { _, _ ->
                            val entered = pinInput.text.toString().trim()
                            val savedPin = data["roomPin"] as? String ?: data["pin"] as? String
                            if (savedPin.isNullOrBlank() || entered != savedPin) {
                                Toast.makeText(this, "Incorrect room PIN.", Toast.LENGTH_LONG).show()
                                showHomeScreen()
                            } else prepareRoomEntry(roomId, roomName, entered)
                        }.show()
                } else prepareRoomEntry(roomId, roomName)
            }
            .addOnFailureListener {
                Toast.makeText(this, "Could not open this room: ${it.localizedMessage}", Toast.LENGTH_LONG).show()
                showHomeScreen()
            }
    }

    private fun prepareRoomEntry(roomId: String, roomName: String, pin: String = "") {
        // A user may occupy only one seat across every voice-room board.
        // Release previous board seats before connecting to the selected board.
        // Cleanup is best-effort: Firestore errors must not block room entry.
        disconnectLiveKitRoom()
        stopSeatHeartbeat()
        clearAllMyRoomSeats {
            if (auth.currentUser == null) return@clearAllMyRoomSeats
            showRoomScreen(roomId, roomName, pin)
        }
    }

    private fun clearAllMyRoomSeats(onComplete: () -> Unit) {
        val uid = auth.currentUser?.uid ?: run { onComplete(); return }
        val db = FirebaseFirestore.getInstance()
        db.collectionGroup("seats").whereEqualTo("occupiedBy", uid).get()
            .addOnSuccessListener { snapshot ->
                if (snapshot.isEmpty) {
                    onComplete()
                    return@addOnSuccessListener
                }
                val batch = db.batch()
                snapshot.documents.forEach { doc ->
                    batch.set(doc.reference, mapOf(
                        "occupiedBy" to "",
                        "occupantName" to "",
                        "occupantPublicUid" to "",
                        "occupantPhotoURL" to "",
                        "lastActiveAt" to FieldValue.delete()
                    ), com.google.firebase.firestore.SetOptions.merge())
                }
                batch.commit()
                    .addOnSuccessListener { onComplete() }
                    .addOnFailureListener {
                        // Do not block room entry if cross-room cleanup is denied by Firestore rules.
                        onComplete()
                    }
            }
            .addOnFailureListener {
                // Collection-group reads may be denied by current Firestore rules.
                // Continue into the selected room; never leave the user stuck on Home.
                onComplete()
            }
    }

    private fun clearStaleRoomSeats(roomId: String, onComplete: () -> Unit) {
        val seats = FirebaseFirestore.getInstance().collection("rooms").document(roomId).collection("seats")
        seats.get().addOnSuccessListener { snapshot ->
            val now = System.currentTimeMillis()
            val stale = snapshot.documents.filter { doc ->
                val uid = doc.getString("occupiedBy").orEmpty()
                if (uid.isBlank()) return@filter false
                val lastActive = doc.getTimestamp("lastActiveAt")
                lastActive == null || now - lastActive.toDate().time > staleSeatTimeoutMs
            }
            if (stale.isEmpty()) {
                onComplete()
                return@addOnSuccessListener
            }
            val batch = FirebaseFirestore.getInstance().batch()
            stale.forEach { doc ->
                batch.set(doc.reference, mapOf(
                    "occupiedBy" to "",
                    "occupantName" to "",
                    "occupantPublicUid" to "",
                    "occupantPhotoURL" to "",
                    "lastActiveAt" to FieldValue.delete()
                ), com.google.firebase.firestore.SetOptions.merge())
            }
            batch.commit().addOnSuccessListener { onComplete() }
                .addOnFailureListener { error ->
                    Toast.makeText(this, "Could not clear inactive seats: ${error.localizedMessage}", Toast.LENGTH_LONG).show()
                    onComplete()
                }
        }.addOnFailureListener { error ->
            Toast.makeText(this, "Could not check inactive seats: ${error.localizedMessage}", Toast.LENGTH_LONG).show()
            onComplete()
        }
    }

    private fun startSeatHeartbeat() {
        stopSeatHeartbeat()
        seatHeartbeatHandler.post(seatHeartbeat)
    }

    private fun stopSeatHeartbeat() {
        seatHeartbeatHandler.removeCallbacks(seatHeartbeat)
    }

    private fun clearMyRoomSeats(roomId: String, onComplete: (() -> Unit)? = null) {
        val uid = auth.currentUser?.uid ?: run { onComplete?.invoke(); return }
        val seats = FirebaseFirestore.getInstance().collection("rooms").document(roomId).collection("seats")
        seats.whereEqualTo("occupiedBy", uid).get()
            .addOnSuccessListener { snapshot ->
                if (snapshot.isEmpty) {
                    onComplete?.invoke()
                    return@addOnSuccessListener
                }
                val batch = FirebaseFirestore.getInstance().batch()
                snapshot.documents.forEach { doc ->
                    batch.set(doc.reference, mapOf(
                        "occupiedBy" to "",
                        "occupantName" to "",
                        "occupantPublicUid" to "",
                        "occupantPhotoURL" to ""
                    ), com.google.firebase.firestore.SetOptions.merge())
                }
                batch.commit()
                    .addOnSuccessListener { onComplete?.invoke() }
                    .addOnFailureListener { error ->
                        Toast.makeText(this, "Could not clear your previous seat: ${error.localizedMessage}", Toast.LENGTH_LONG).show()
                        onComplete?.invoke()
                    }
            }
            .addOnFailureListener { error ->
                Toast.makeText(this, "Could not check your previous seat: ${error.localizedMessage}", Toast.LENGTH_LONG).show()
                onComplete?.invoke()
            }
    }

    private fun showRoomScreen(roomId: String, roomName: String, pin: String = "") {
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        currentScreen = "ROOM"
        currentRoomId = roomId
        startSeatHeartbeat()
        seatListener?.remove()
        roomMessagesListener?.remove()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(60), dp(16), dp(16))
            setBackgroundColor(0xFF0B071C.toInt())
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val roomPhotoFrame = FrameLayout(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(0xFF38245A.toInt())
                setStroke(dp(1), 0xFF9A69D5.toInt())
            }
            clipChildren = true
            clipToPadding = true
        }
        val roomPhotoFallback = TextView(this).apply {
            text = "♫"
            textSize = 23f
            gravity = Gravity.CENTER
            setTextColor(0xFFE9D9FF.toInt())
        }
        val roomPhoto = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(0xFF38245A.toInt())
            }
            visibility = View.GONE
        }
        roomPhotoFrame.addView(roomPhotoFallback, FrameLayout.LayoutParams(-1, -1))
        roomPhotoFrame.addView(roomPhoto, FrameLayout.LayoutParams(-1, -1))
        header.addView(roomPhotoFrame, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(10) })
        val roomTitles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val roomNameRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        roomNameRow.addView(TextView(this).apply {
            text = roomName
            textSize = 17f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(yellow)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        val memberJoinButton = TextView(this).apply {
            text = "♙+"
            textSize = 17f
            gravity = Gravity.CENTER
            setTextColor(-1)
            contentDescription = "Join group as a member"
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFF58318A.toInt())
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), 0xFFB77AFF.toInt())
            }
            setPadding(dp(10), dp(5), dp(10), dp(5))
            setOnClickListener { joinOrLeaveRoomMembership(roomId, this) }
        }
        roomNameRow.addView(memberJoinButton, LinearLayout.LayoutParams(dp(48), dp(34)).apply {
            marginStart = dp(6)
        })
        roomTitles.addView(roomNameRow)
        roomTitles.addView(TextView(this).apply {
            text = "ID: $roomId"
            textSize = 10f
            maxLines = 1
            setTextColor(0xFFCCBDE8.toInt())
        })
        roomTitles.isClickable = true
        roomTitles.contentDescription = "Open Group Settings"
        roomTitles.setOnClickListener { showGroupSettings(roomId, roomName) }
        header.addView(roomTitles, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(TextView(this).apply {
            text = "⋮"
            textSize = 27f
            gravity = Gravity.CENTER
            setTextColor(-1)
            setPadding(dp(12), dp(2), dp(4), dp(2))
            contentDescription = "Room menu"
            setOnClickListener {
                android.app.AlertDialog.Builder(this@MainActivity)
                    .setItems(arrayOf("Leave")) { _, _ -> showHomeScreen() }
                    .show()
            }
        }, LinearLayout.LayoutParams(dp(44), dp(48)))
        root.addView(header)
        // Keep the seat grid in its previous position while moving only the header up.
        root.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp(30)) })
        FirebaseFirestore.getInstance().collection("rooms").document(roomId).get()
            .addOnSuccessListener { room ->
                val photoUrl = room.getString("photoURL")?.takeIf { it.isNotBlank() }
                    ?: room.getString("photoUrl")?.takeIf { it.isNotBlank() }
                    ?: room.getString("imageUrl")?.takeIf { it.isNotBlank() }
                if (!photoUrl.isNullOrBlank()) loadSeatPhoto(roomPhoto, roomPhotoFallback, photoUrl)
                val wallpaperUrl = room.getString("wallpaperURL")?.takeIf { it.isNotBlank() }
                    ?: room.getString("wallpaperUrl")?.takeIf { it.isNotBlank() }
                if (!wallpaperUrl.isNullOrBlank()) loadRoomWallpaper(root, wallpaperUrl)
            }

        // Seat grid now starts directly below the group header.
        val seatGrid = GridLayout(this).apply { columnCount = 4; rowCount = 3; useDefaultMargins = false }
        val avatarViews = mutableMapOf<Int, TextView>()
        val imageViews = mutableMapOf<Int, ImageView>()
        val uidViews = mutableMapOf<Int, TextView>()
        val nameViews = mutableMapOf<Int, TextView>()
        val lockViews = mutableMapOf<Int, View>()
        (1..12).forEach { number ->
            val seatColumn = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(1), dp(3), dp(1), dp(5))
            }
            val avatar = TextView(this).apply {
                text = if (number == 1) "♛" else "+"
                textSize = 20f
                gravity = Gravity.CENTER
                setTextColor(-1)
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(if (number == 1) 0xFF75521A.toInt() else 0xFF30204F.toInt())
                    setStroke(dp(1), if (number == 1) 0xFFFFD400.toInt() else 0xFF8B5CC2.toInt())
                }
                contentDescription = "Seat $number"
                setOnClickListener {
                    val occupant = tag as? String
                    if (!occupant.isNullOrBlank()) {
                        val label = nameViews[number]
                        val shownName = label?.tag as? String ?: "User"
                        val showingName = label?.contentDescription == "showing-name"
                        label?.text = if (showingName) number.toString() else shownName
                        label?.contentDescription = if (showingName) "showing-number" else "showing-name"
                        val shownUid = uidViews[number]?.tag as? String
                        android.app.AlertDialog.Builder(this@MainActivity)
                            .setTitle(shownName.ifBlank { "User Profile" })
                            .setMessage("Public UID: ${shownUid?.takeIf { it.isNotBlank() } ?: "Not assigned"}")
                            .setPositiveButton("Close", null)
                            .show()
                    } else {
                        showSeatOptions(roomId, number)
                    }
                }
                setOnLongClickListener {
                    if ((tag as? String) == auth.currentUser?.uid) {
                        toggleRoomSeat(roomId, number)
                        true
                    } else false
                }
            }
            val avatarFrame = FrameLayout(this).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(0xFF211536.toInt())
                    setStroke(dp(2), if (number == 1) 0xFFFFD400.toInt() else 0xFF9A69D5.toInt())
                }
                setPadding(dp(2), dp(2), dp(2), dp(2))
            }
            val profileImage = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                clipToOutline = true
                visibility = View.GONE
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(0xFF30204F.toInt())
                }
            }
            avatarFrame.addView(profileImage, FrameLayout.LayoutParams(-1, -1))
            avatar.background = null
            avatarFrame.addView(avatar, FrameLayout.LayoutParams(-1, -1))
            val lockIcon = object : View(this) {
                private val lockPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    color = 0xFFE8D9FF.toInt()
                    style = android.graphics.Paint.Style.STROKE
                    strokeWidth = dp(2).toFloat()
                    strokeCap = android.graphics.Paint.Cap.ROUND
                    strokeJoin = android.graphics.Paint.Join.ROUND
                }
                private val bodyPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    color = 0xFFE8D9FF.toInt()
                    style = android.graphics.Paint.Style.FILL
                }
                override fun onDraw(canvas: android.graphics.Canvas) {
                    super.onDraw(canvas)
                    val cx = width / 2f
                    val top = height * 0.18f
                    val bodyTop = height * 0.48f
                    val body = android.graphics.RectF(width * 0.22f, bodyTop, width * 0.78f, height * 0.86f)
                    canvas.drawRoundRect(body, dp(3).toFloat(), dp(3).toFloat(), bodyPaint)
                    val shackle = android.graphics.RectF(cx - width * 0.19f, top, cx + width * 0.19f, height * 0.62f)
                    canvas.drawArc(shackle, 180f, 180f, false, lockPaint)
                    canvas.drawLine(shackle.left, height * 0.39f, shackle.left, bodyTop, lockPaint)
                    canvas.drawLine(shackle.right, height * 0.39f, shackle.right, bodyTop, lockPaint)
                    canvas.drawCircle(cx, height * 0.64f, dp(2).toFloat(), android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF38245A.toInt() })
                }
            }.apply { visibility = View.GONE; contentDescription = "Locked seat" }
            avatarFrame.addView(lockIcon, FrameLayout.LayoutParams(dp(24), dp(28), Gravity.CENTER))
            lockViews[number] = lockIcon
            seatColumn.addView(avatarFrame, LinearLayout.LayoutParams(dp(52), dp(52)))
            val uidLabel = TextView(this).apply {
                text = number.toString()
                textSize = 9f
                gravity = Gravity.CENTER
                setTextColor(0xFFFFD76A.toInt())
                maxLines = 1
            }
            uidLabel.visibility = android.view.View.GONE
            seatColumn.addView(uidLabel, LinearLayout.LayoutParams(-1, 0))
            val nameLabel = TextView(this).apply {
                text = number.toString()
                textSize = 10f
                gravity = Gravity.CENTER
                setTextColor(0xFFCCBDE8.toInt())
                maxLines = 1
                tag = "Empty"
                contentDescription = "showing-number"
            }
            seatColumn.addView(nameLabel, LinearLayout.LayoutParams(-1, dp(24)))
            avatarViews[number] = avatar
            imageViews[number] = profileImage
            uidViews[number] = uidLabel
            nameViews[number] = nameLabel
            val seatRow = (number - 1) / 4
            val seatCol = (number - 1) % 4
            val cell = GridLayout.LayoutParams(
                GridLayout.spec(seatRow, 1f),
                GridLayout.spec(seatCol, 1f)
            ).apply {
                width = 0
                height = dp(86)
                setMargins(dp(2), dp(4), dp(2), dp(5))
            }
            seatGrid.addView(seatColumn, cell)
        }
        root.addView(seatGrid, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(0); bottomMargin = dp(12) })
        val chatScroll = ScrollView(this).apply {
            isFillViewport = false
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFF120D20.toInt())
                cornerRadius = dp(12).toFloat()
            }
        }
        val chatMessages = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(6), dp(10), dp(6))
        }
        chatScroll.addView(chatMessages)
        // Chat expands to fill all available space above the fixed message dock.
        root.addView(chatScroll, LinearLayout.LayoutParams(-1, 0, 1f).apply {
            topMargin = dp(4)
            bottomMargin = dp(4)
        })

        // Compact bottom control dock styled after the supplied voice-room reference.
        val dock = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(5), dp(5), dp(5), dp(5))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xE8171027.toInt())
                cornerRadius = dp(30).toFloat()
                setStroke(dp(1), 0xFF49306C.toInt())
            }
        }
        fun addDockItem(label: String, description: String, weight: Float = 1f, action: () -> Unit) {
            dock.addView(TextView(this).apply {
                text = label
                contentDescription = description
                textSize = 21f
                gravity = Gravity.CENTER
                setTextColor(-1)
                setPadding(0, dp(6), 0, dp(6))
                setOnClickListener { action() }
            }, LinearLayout.LayoutParams(0, dp(44), weight))
        }
        addDockItem("🎙", "Mic") {
            toggleLiveKitMic()
        }
        val messageInput = EditText(this).apply {
            hint = "Enter message..."
            textSize = 13f
            isSingleLine = true
            setTextColor(-1)
            setHintTextColor(0xFFB9A9D5.toInt())
            setPadding(dp(9), 0, dp(5), 0)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0x332F2147)
                cornerRadius = dp(22).toFloat()
                setStroke(dp(1), 0x665C477B)
            }
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEND) {
                    val typed = text.toString().trim()
                    if (typed.isNotEmpty()) {
                        sendRoomMessage(roomId, typed)
                        text.clear()
                    }
                    true
                } else false
            }
        }
        dock.addView(messageInput, LinearLayout.LayoutParams(0, dp(40), 2.15f).apply {
            marginStart = dp(2); marginEnd = dp(2)
        })
        addDockItem("☺", "Emoji") {
            val emojiChoices = arrayOf("😀", "😂", "😍", "🥰", "😎", "😭", "👏", "❤️", "🔥", "🎉", "👍", "😘")
            android.app.AlertDialog.Builder(this)
                .setTitle("Choose an Emoji")
                .setItems(emojiChoices) { _, which ->
                    messageInput.append(emojiChoices[which])
                    messageInput.requestFocus()
                }.show()
        }
        addDockItem("★", "Send message") {
            val typed = messageInput.text.toString().trim()
            if (typed.isNotEmpty()) {
                sendRoomMessage(roomId, typed)
                messageInput.text.clear()
            } else showRoomMessageDialog(roomId)
        }
        addDockItem("💬", "Room chat") {
            showRoomMessageDialog(roomId)
        }
        addDockItem("⊞", "Games") {
            startActivity(android.content.Intent(this, RoomGameActivity::class.java).putExtra("roomId", roomId))
        }
        addDockItem("🎁", "Gift") {
            val gifts = arrayOf("Rose", "Heart", "Star", "Diamond")
            android.app.AlertDialog.Builder(this)
                .setTitle("Gift Box")
                .setItems(gifts) { _, which ->
                    Toast.makeText(this, gifts[which] + " gift feature is not connected yet.", Toast.LENGTH_LONG).show()
                }.show()
        }
        root.addView(dock, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(8)
            bottomMargin = dp(4)
        })
        setContentView(root)
        connectLiveKitRoom(roomId, roomName, pin)

        val messagesRef = FirebaseFirestore.getInstance().collection("rooms").document(roomId)
            .collection("messages")
        // Start each visit after the latest message already in the room.
        // Earlier chat stays stored for other members but is not shown to this user on re-entry.
        messagesRef.orderBy("createdAt", com.google.firebase.firestore.Query.Direction.DESCENDING)
            .limit(1).get()
            .addOnSuccessListener { latest ->
                if (currentScreen != "ROOM" || currentRoomId != roomId) return@addOnSuccessListener
                val lastSeenAt = latest.documents.firstOrNull()?.getTimestamp("createdAt")
                var freshMessagesQuery: com.google.firebase.firestore.Query = messagesRef
                if (lastSeenAt != null) {
                    freshMessagesQuery = freshMessagesQuery.whereGreaterThan("createdAt", lastSeenAt)
                }
                roomMessagesListener = freshMessagesQuery
                    .orderBy("createdAt", com.google.firebase.firestore.Query.Direction.ASCENDING)
                    .limitToLast(60)
                    .addSnapshotListener { snapshot, error ->
                        if (error != null) {
                            chatMessages.removeAllViews()
                            chatMessages.addView(TextView(this).apply {
                                text = "Chat unavailable. Check Firestore message permissions."
                                textSize = 11f
                                setTextColor(0xFFFFB4AB.toInt())
                            })
                            return@addSnapshotListener
                        }
                        chatMessages.removeAllViews()
                        snapshot?.documents.orEmpty().forEach { message ->
                            val sender = message.getString("senderName")?.takeIf { it.isNotBlank() } ?: "User"
                            val body = message.getString("text").orEmpty()
                            if (body.isNotBlank()) chatMessages.addView(TextView(this).apply {
                                text = "$sender: $body"
                                textSize = 13f
                                setTextColor(0xFFF1E9FF.toInt())
                                setPadding(dp(2), dp(4), dp(2), dp(4))
                            })
                        }
                        chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
                    }
            }
            .addOnFailureListener {
                if (currentScreen == "ROOM" && currentRoomId == roomId) {
                    chatMessages.removeAllViews()
                    chatMessages.addView(TextView(this).apply {
                        text = "Could not load new messages."
                        textSize = 11f
                        setTextColor(0xFFFFB4AB.toInt())
                    })
                }
            }

        seatListener = FirebaseFirestore.getInstance().collection("rooms").document(roomId)
            .collection("seats").addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Toast.makeText(this, "Could not load seats. Check Firestore permissions.", Toast.LENGTH_LONG).show()
                    return@addSnapshotListener
                }
                snapshot?.documents.orEmpty().forEach { doc ->
                    val number = doc.getLong("seatNumber")?.toInt() ?: doc.id.toIntOrNull() ?: return@forEach
                    if (number !in 1..12) return@forEach
                    val occupantUid = doc.getString("occupiedBy").orEmpty()
                    val occupantName = doc.getString("occupantName").orEmpty()
                    val publicUid = doc.getString("occupantPublicUid").orEmpty()
                    val photoUrl = doc.getString("occupantPhotoURL").orEmpty()
                    val locked = doc.getBoolean("locked") == true
                    val avatar = avatarViews[number] ?: return@forEach
                    val profileImage = imageViews[number] ?: return@forEach
                    avatar.tag = occupantUid
                    val uidLabel = uidViews[number] ?: return@forEach
                    val nameLabel = nameViews[number] ?: return@forEach
                    avatar.text = when {
                        locked -> ""
                        occupantUid.isNotBlank() && photoUrl.isNotBlank() -> ""
                        occupantUid.isNotBlank() -> occupantName.firstOrNull()?.uppercase() ?: "U"
                        number == 1 -> "♛"
                        else -> "+"
                    }
                    lockViews[number]?.visibility = if (locked) View.VISIBLE else View.GONE
                    if (!locked && occupantUid.isNotBlank() && photoUrl.isNotBlank()) {
                        loadSeatPhoto(profileImage, avatar, photoUrl)
                    } else {
                        profileImage.tag = null
                        profileImage.setImageDrawable(null)
                        profileImage.visibility = View.GONE
                    }
                    uidLabel.text = publicUid
                    uidLabel.tag = publicUid
                    uidLabel.visibility = android.view.View.GONE
                    nameLabel.tag = occupantName.ifBlank { "User" }
                    nameLabel.text = when {
                        locked -> "Locked"
                        occupantUid.isNotBlank() -> occupantName.ifBlank { "User" }
                        else -> number.toString()
                    }
                    nameLabel.contentDescription = if (occupantUid.isNotBlank()) "showing-name" else "showing-number"
                    avatar.background = android.graphics.drawable.GradientDrawable().apply {
                        shape = android.graphics.drawable.GradientDrawable.OVAL
                        setColor(if (!locked && occupantUid.isNotBlank() && photoUrl.isNotBlank()) 0x00000000 else when {
                            locked -> 0xFF48404F.toInt()
                            occupantUid.isNotBlank() -> 0xFF315B53.toInt()
                            number == 1 -> 0xFF75521A.toInt()
                            else -> 0xFF30204F.toInt()
                        })
                        setStroke(dp(1), when {
                            locked -> 0xFF817889.toInt()
                            number == 1 -> 0xFFFFD400.toInt()
                            occupantUid.isNotBlank() -> 0xFF54C7A2.toInt()
                            else -> 0xFF8B5CC2.toInt()
                        })
                    }
                }
            }
    }


    private fun joinOrLeaveRoomMembership(roomId: String, button: TextView) {
        val user = auth.currentUser ?: run {
            Toast.makeText(this, "Please sign in first.", Toast.LENGTH_SHORT).show()
            return
        }
        val db = FirebaseFirestore.getInstance()
        val roomRef = db.collection("rooms").document(roomId)
        val userRef = db.collection("users").document(user.uid)
        userRef.get().addOnSuccessListener { profile ->
            val displayName = profile.getString("name")?.takeIf { it.isNotBlank() }
                ?: user.displayName ?: "LAKA User"
            val photoUrl = profile.getString("photoURL").orEmpty()
                .ifBlank { profile.getString("photoUrl").orEmpty() }
                .ifBlank { user.photoUrl?.toString().orEmpty() }
            db.runTransaction { transaction ->
                val room = transaction.get(roomRef)
                if (!room.exists() || room.getBoolean("isOpen") == false) {
                    throw IllegalStateException("This group is not available.")
                }
                val members = (room.get("memberUids") as? List<*>)?.filterIsInstance<String>()?.toMutableList()
                    ?: mutableListOf()
                val alreadyMember = members.contains(user.uid)
                if (alreadyMember) {
                    members.remove(user.uid)
                    transaction.update(roomRef, mapOf(
                        "memberUids" to members,
                        "memberCount" to members.size
                    ))
                    false
                } else {
                    members.add(user.uid)
                    transaction.update(roomRef, mapOf(
                        "memberUids" to members,
                        "memberCount" to members.size,
                        "memberProfiles.${user.uid}" to mapOf(
                            "name" to displayName,
                            "photoURL" to photoUrl,
                            "joinedAt" to FieldValue.serverTimestamp()
                        )
                    ))
                    true
                }
            }.addOnSuccessListener { joined ->
                button.text = if (joined) "✓" else "♙+"
                button.contentDescription = if (joined) "Leave group membership" else "Join group as a member"
                Toast.makeText(this, if (joined) "You joined this group." else "You left this group.", Toast.LENGTH_SHORT).show()
            }.addOnFailureListener { error ->
                Toast.makeText(this, error.localizedMessage ?: "Could not update membership.", Toast.LENGTH_LONG).show()
            }
        }.addOnFailureListener {
            Toast.makeText(this, "Could not load your profile.", Toast.LENGTH_SHORT).show()
        }
        roomRef.get().addOnSuccessListener { room ->
            val members = (room.get("memberUids") as? List<*>)?.filterIsInstance<String>().orEmpty()
            button.text = if (members.contains(user.uid)) "✓" else "♙+"
        }
    }

    private fun loadRoomWallpaper(target: View, wallpaperUrl: String) {
        Thread {
            val bitmap = try {
                if (wallpaperUrl.startsWith("data:image/")) {
                    val bytes = Base64.decode(wallpaperUrl.substringAfter(","), Base64.DEFAULT)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                } else if (wallpaperUrl.startsWith("https://")) {
                    URL(wallpaperUrl).openConnection().apply {
                        connectTimeout = 8000
                        readTimeout = 8000
                    }.getInputStream().use { BitmapFactory.decodeStream(it) }
                } else null
            } catch (_: Exception) {
                null
            }
            runOnUiThread {
                if (currentScreen == "ROOM" && bitmap != null) {
                    val drawable = android.graphics.drawable.BitmapDrawable(resources, bitmap).apply {
                        alpha = 105
                    }
                    target.background = android.graphics.drawable.LayerDrawable(arrayOf(
                        android.graphics.drawable.ColorDrawable(0xFF0B071C.toInt()),
                        drawable
                    ))
                }
            }
        }.start()
    }

    private fun loadSeatPhoto(imageView: ImageView, placeholder: TextView, photoUrl: String) {
        if (imageView.tag == photoUrl && imageView.drawable != null) {
            imageView.visibility = View.VISIBLE
            placeholder.visibility = View.GONE
            return
        }
        val fallbackText = placeholder.text.toString()
        imageView.tag = photoUrl
        imageView.setImageDrawable(null)
        imageView.visibility = View.GONE
        placeholder.visibility = View.VISIBLE
        Thread {
            val bitmap = try {
                if (photoUrl.startsWith("data:image/")) {
                    val encoded = photoUrl.substringAfter(",")
                    val bytes = Base64.decode(encoded, Base64.DEFAULT)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                } else {
                    URL(photoUrl).openConnection().apply {
                        connectTimeout = 8000
                        readTimeout = 8000
                    }.getInputStream().use { BitmapFactory.decodeStream(it) }
                }
            } catch (_: Exception) {
                null
            }
            runOnUiThread {
                if (imageView.tag == photoUrl) {
                    if (bitmap != null) {
                        imageView.setImageBitmap(bitmap)
                        imageView.visibility = View.VISIBLE
                        placeholder.visibility = View.GONE
                    } else {
                        imageView.visibility = View.GONE
                        placeholder.text = fallbackText
                        placeholder.visibility = View.VISIBLE
                    }
                }
            }
        }.start()
    }

    private fun showSeatOptions(roomId: String, seatNumber: Int) {
        val current = auth.currentUser ?: run {
            Toast.makeText(this, "Please sign in first.", Toast.LENGTH_SHORT).show()
            return
        }
        val roomRef = FirebaseFirestore.getInstance().collection("rooms").document(roomId)
        roomRef.get().addOnSuccessListener { room ->
            val ownerUid = room.getString("ownerUid").orEmpty()
                .ifBlank { room.getString("createdBy").orEmpty() }
            val adminUids = (room.get("adminUids") as? List<*>)?.filterIsInstance<String>().orEmpty()
            val canManage = current.uid == ownerUid || adminUids.contains(current.uid)
            val seatRef = roomRef.collection("seats").document(seatNumber.toString())
            seatRef.get().addOnSuccessListener { seat ->
                val locked = seat.getBoolean("locked") == true
                val occupiedBy = seat.getString("occupiedBy").orEmpty()
                if (occupiedBy.isNotBlank() && occupiedBy != current.uid) {
                    Toast.makeText(this, "This seat is already occupied.", Toast.LENGTH_SHORT).show()
                    return@addOnSuccessListener
                }
                val lockLabel = if (locked) "Unlock mic" else "Lock mic"
                showNeonSeatMenu(
                    seatNumber = seatNumber,
                    lockLabel = lockLabel,
                    onGoOnMic = {
                        if (seatNumber == 1 && !canManage) {
                            Toast.makeText(this, "The Host Seat is reserved for the Group Owner or Admin.", Toast.LENGTH_LONG).show()
                        } else {
                            toggleRoomSeat(roomId, seatNumber)
                        }
                    },
                    onLockMic = {
                        if (seatNumber == 1) {
                            Toast.makeText(this, "The Host Seat cannot be locked.", Toast.LENGTH_SHORT).show()
                        } else {
                            setRoomSeatLock(roomId, seatNumber, !locked)
                        }
                    }
                )
            }.addOnFailureListener {
                Toast.makeText(this, "Could not load seat.", Toast.LENGTH_SHORT).show()
            }
        }.addOnFailureListener {
            Toast.makeText(this, "Could not check room permissions.", Toast.LENGTH_LONG).show()
        }
    }

    private fun showNeonSeatMenu(
        seatNumber: Int,
        lockLabel: String,
        onGoOnMic: () -> Unit,
        onLockMic: () -> Unit
    ) {
        val menu = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(4))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFF211333.toInt())
                cornerRadius = dp(20).toFloat()
                setStroke(dp(2), 0xFFB36BFF.toInt())
            }
            elevation = dp(14).toFloat()
        }
        var dialog: android.app.AlertDialog? = null

        fun addAction(icon: String, label: String, color: Int, action: () -> Unit) {
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), 0, dp(10), 0)
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(color)
                    cornerRadius = dp(13).toFloat()
                    setStroke(dp(1), 0x66FFFFFF)
                }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    dialog?.dismiss()
                    action()
                }
            }
            item.addView(TextView(this).apply {
                text = icon
                textSize = 19f
                gravity = Gravity.CENTER
                setTextColor(-1)
            }, LinearLayout.LayoutParams(dp(34), -1))
            item.addView(View(this).apply {
                setBackgroundColor(0xBFFFFFFF.toInt())
            }, LinearLayout.LayoutParams(dp(1), dp(24)).apply {
                marginStart = dp(3)
                marginEnd = dp(10)
            })
            item.addView(TextView(this).apply {
                text = label
                textSize = 14f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(-1)
                gravity = Gravity.CENTER_VERTICAL
            }, LinearLayout.LayoutParams(0, -1, 1f))
            menu.addView(item, LinearLayout.LayoutParams(-1, dp(46)).apply {
                bottomMargin = dp(8)
            })
        }

        addAction("🎙", "Go on mic", 0xFF168A58.toInt(), onGoOnMic)
        addAction("🔒", lockLabel, 0xFFB96B19.toInt(), onLockMic)
        addAction("✕", "Cancel", 0xFFB83263.toInt()) { }

        dialog = android.app.AlertDialog.Builder(this)
            .setView(menu)
            .create()
        dialog?.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog?.show()
        dialog?.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog?.window?.setLayout(dp(218), -2)
    }

    private fun setRoomSeatLock(roomId: String, seatNumber: Int, shouldLock: Boolean) {
        val current = auth.currentUser ?: return
        if (seatNumber == 1) {
            Toast.makeText(this, "The Host Seat cannot be locked.", Toast.LENGTH_SHORT).show()
            return
        }
        val db = FirebaseFirestore.getInstance()
        val roomRef = db.collection("rooms").document(roomId)
        val seatRef = roomRef.collection("seats").document(seatNumber.toString())
        roomRef.get().addOnSuccessListener { room ->
            val ownerUid = room.getString("ownerUid").orEmpty()
                .ifBlank { room.getString("createdBy").orEmpty() }
            val adminUids = (room.get("adminUids") as? List<*>)?.filterIsInstance<String>().orEmpty()
            if (current.uid != ownerUid && !adminUids.contains(current.uid)) {
                Toast.makeText(this, "Only the Group Owner or Admin can lock seats.", Toast.LENGTH_LONG).show()
                return@addOnSuccessListener
            }
            db.runTransaction { transaction ->
                val seat = transaction.get(seatRef)
                val occupiedBy = seat.getString("occupiedBy").orEmpty()
                if (occupiedBy.isNotBlank()) {
                    throw IllegalStateException("Only an empty seat can be locked or unlocked.")
                }
                transaction.set(seatRef, mapOf(
                    "seatNumber" to seatNumber,
                    "occupiedBy" to "",
                    "locked" to shouldLock
                ), com.google.firebase.firestore.SetOptions.merge())
                null
            }.addOnSuccessListener {
                Toast.makeText(this, if (shouldLock) "Seat locked." else "Seat unlocked.", Toast.LENGTH_SHORT).show()
            }.addOnFailureListener { error ->
                Toast.makeText(this, error.localizedMessage ?: "Could not update seat lock.", Toast.LENGTH_LONG).show()
            }
        }.addOnFailureListener {
            Toast.makeText(this, "Could not verify room permissions.", Toast.LENGTH_LONG).show()
        }
    }

    private fun toggleRoomSeat(roomId: String, seatNumber: Int) {
        val current = auth.currentUser
        if (current == null) {
            Toast.makeText(this, "Please sign in first.", Toast.LENGTH_SHORT).show()
            return
        }
        val db = FirebaseFirestore.getInstance()
        db.collection("users").document(current.uid).get()
            .addOnSuccessListener { profile ->
                val publicUid = profile.getString("publicUid").orEmpty()
                val displayName = profile.getString("name")?.takeIf { it.isNotBlank() }
                    ?: current.displayName?.takeIf { it.isNotBlank() } ?: "LAKA User"
                val photoUrl = profile.getString("photoURL")?.takeIf { it.isNotBlank() }
                    ?: profile.getString("photoUrl")?.takeIf { it.isNotBlank() }
                    ?: current.photoUrl?.toString().orEmpty()
                val roomRef = db.collection("rooms").document(roomId)
                val seats = roomRef.collection("seats")
                val refs = (1..12).map { seats.document(it.toString()) }
                db.runTransaction { transaction ->
                    val room = transaction.get(roomRef)
                    val ownerUid = room.getString("ownerUid").orEmpty()
                        .ifBlank { room.getString("createdBy").orEmpty() }
                    val adminUids = (room.get("adminUids") as? List<*>)?.filterIsInstance<String>().orEmpty()
                    val canUseHostSeat = current.uid == ownerUid || adminUids.contains(current.uid)
                    if (seatNumber == 1 && !canUseHostSeat) {
                        throw IllegalStateException("The Host Seat is reserved for the Group Owner or Admin.")
                    }
                    val snapshots = refs.map { ref -> transaction.get(ref) }
                    val targetIndex = seatNumber - 1
                    val target = snapshots[targetIndex]
                    if (target.getBoolean("locked") == true) throw IllegalStateException("This seat is locked.")
                    val targetOccupant = target.getString("occupiedBy").orEmpty()
                    if (targetOccupant.isNotBlank() && targetOccupant != current.uid) {
                        throw IllegalStateException("This seat is already occupied.")
                    }
                    if (targetOccupant == current.uid) {
                        transaction.set(refs[targetIndex], mapOf(
                            "seatNumber" to seatNumber, "occupiedBy" to "", "occupantName" to "",
                            "occupantPublicUid" to "", "occupantPhotoURL" to "", "lastActiveAt" to FieldValue.delete(), "locked" to (target.getBoolean("locked") == true)
                        ), com.google.firebase.firestore.SetOptions.merge())
                    } else {
                        snapshots.forEachIndexed { index, snapshot ->
                            if (snapshot.getString("occupiedBy") == current.uid) {
                                transaction.set(refs[index], mapOf(
                                    "seatNumber" to (index + 1), "occupiedBy" to "", "occupantName" to "",
                                    "occupantPublicUid" to "", "occupantPhotoURL" to "", "lastActiveAt" to FieldValue.delete(), "locked" to (snapshot.getBoolean("locked") == true)
                                ), com.google.firebase.firestore.SetOptions.merge())
                            }
                        }
                        transaction.set(refs[targetIndex], mapOf(
                            "seatNumber" to seatNumber, "occupiedBy" to current.uid,
                            "occupantName" to displayName, "occupantPublicUid" to publicUid,
                            "occupantPhotoURL" to photoUrl, "lastActiveAt" to FieldValue.serverTimestamp(), "locked" to false
                        ), com.google.firebase.firestore.SetOptions.merge())
                    }
                    null
                }.addOnSuccessListener {
                    // Seat state updates silently; no success popup.
                }.addOnFailureListener { failure ->
                    Toast.makeText(this, failure.localizedMessage ?: "Could not update seat.", Toast.LENGTH_LONG).show()
                }
            }
            .addOnFailureListener { failure ->
                Toast.makeText(this, "Could not load your profile: " + (failure.localizedMessage ?: "Unknown error"), Toast.LENGTH_LONG).show()
            }
    }

    private fun showGroupSettings(roomId: String, currentRoomName: String) {
        val db = FirebaseFirestore.getInstance()
        val user = auth.currentUser ?: return
        val roomRef = db.collection("rooms").document(roomId)
        roomRef.get().addOnSuccessListener { room ->
            if (!room.exists()) {
                Toast.makeText(this, "Group not found.", Toast.LENGTH_SHORT).show()
                return@addOnSuccessListener
            }
            val ownerUid = room.getString("ownerUid").orEmpty()
                .ifBlank { room.getString("createdBy").orEmpty() }
            if (ownerUid != user.uid) {
                android.app.AlertDialog.Builder(this)
                    .setTitle("Group Settings")
                    .setMessage("Only the group owner can manage this group.")
                    .setPositiveButton("OK", null).show()
                return@addOnSuccessListener
            }

            val panel = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(18), dp(6), dp(18), dp(4))
            }
            val nameInput = EditText(this).apply {
                hint = "Group name"
                setText(room.getString("name") ?: currentRoomName)
                isSingleLine = true
            }
            val descriptionInput = EditText(this).apply {
                hint = "Group description"
                setText(room.getString("description").orEmpty())
                minLines = 2
                maxLines = 3
            }
            val photoInput = EditText(this).apply {
                hint = "Group photo URL (optional)"
                setText(room.getString("photoURL").orEmpty())
                isSingleLine = true
            }
            val wallpaperInput = EditText(this).apply {
                hint = "Room wallpaper URL (optional)"
                setText(room.getString("wallpaperURL").orEmpty())
                isSingleLine = true
            }
            var selectedPhotoData: String? = null
            var selectedWallpaperData: String? = null
            val choosePhotoButton = Button(this).apply {
                text = "Choose Group Photo from Gallery"
                setOnClickListener {
                    pendingGroupImageRoomId = roomId
                    pendingGroupImageField = "photoURL"
                    val pick = android.content.Intent(android.content.Intent.ACTION_GET_CONTENT).apply { type = "image/*" }
                    startActivityForResult(android.content.Intent.createChooser(pick, "Select group photo"), 703)
                }
            }
            val chooseWallpaperButton = Button(this).apply {
                text = "Choose Room Wallpaper from Gallery"
                setOnClickListener {
                    pendingGroupImageRoomId = roomId
                    pendingGroupImageField = "wallpaperURL"
                    val pick = android.content.Intent(android.content.Intent.ACTION_GET_CONTENT).apply { type = "image/*" }
                    startActivityForResult(android.content.Intent.createChooser(pick, "Select room wallpaper"), 704)
                }
            }
            val adminsInput = EditText(this).apply {
                hint = "Admin UIDs, comma separated"
                setText((room.get("adminUids") as? List<*>)?.filterIsInstance<String>()?.joinToString(", ").orEmpty())
                minLines = 2
                maxLines = 3
            }
            val privateCheck = CheckBox(this).apply {
                text = "Private room (require PIN)"
                setTextColor(-1)
                isChecked = room.getBoolean("isPrivate") == true
            }
            val pinInput = EditText(this).apply {
                hint = "Room PIN (4-8 digits)"
                inputType = 2
                setText(room.getString("roomPin").orEmpty())
                isSingleLine = true
            }
            listOf(
                "Group name" to nameInput,
                "Description" to descriptionInput,
                "Group photo" to photoInput,
                "Group photo picker" to choosePhotoButton,
                "Room wallpaper" to wallpaperInput,
                "Wallpaper picker" to chooseWallpaperButton,
                "Admin UID list" to adminsInput,
                "Private room" to privateCheck,
                "Room PIN" to pinInput
            ).forEach { (label, view) ->
                panel.addView(TextView(this).apply {
                    text = label
                    textSize = 12f
                    setTextColor(0xFFBFA8E8.toInt())
                    setPadding(0, dp(8), 0, dp(2))
                })
                panel.addView(view, LinearLayout.LayoutParams(-1, -2))
            }
            val scroll = ScrollView(this).apply { addView(panel) }
            android.app.AlertDialog.Builder(this)
                .setTitle("Group Settings")
                .setView(scroll)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save") { _, _ ->
                    val newName = nameInput.text.toString().trim()
                    val photoUrl = photoInput.text.toString().trim()
                    val wallpaperUrl = wallpaperInput.text.toString().trim()
                    val pin = pinInput.text.toString().trim()
                    if (newName.isBlank()) {
                        Toast.makeText(this, "Group name cannot be empty.", Toast.LENGTH_SHORT).show()
                        return@setPositiveButton
                    }
                    if (photoUrl.isNotBlank() && !photoUrl.startsWith("https://") && !photoUrl.startsWith("data:image/")) {
                        Toast.makeText(this, "Choose a photo from Gallery or enter an HTTPS URL.", Toast.LENGTH_LONG).show()
                        return@setPositiveButton
                    }
                    if (wallpaperUrl.isNotBlank() && !wallpaperUrl.startsWith("https://") && !wallpaperUrl.startsWith("data:image/")) {
                        Toast.makeText(this, "Choose a wallpaper from Gallery or enter an HTTPS URL.", Toast.LENGTH_LONG).show()
                        return@setPositiveButton
                    }
                    if (privateCheck.isChecked && !pin.matches(Regex("\\d{4,8}"))) {
                        Toast.makeText(this, "Private rooms need a 4-8 digit PIN.", Toast.LENGTH_LONG).show()
                        return@setPositiveButton
                    }
                    val adminUids = adminsInput.text.toString().split(",")
                        .map { it.trim() }.filter { it.isNotBlank() && it != ownerUid }.distinct()
                    val updates = hashMapOf<String, Any>(
                        "name" to newName,
                        "description" to descriptionInput.text.toString().trim(),
                        "photoURL" to photoUrl,
                        "wallpaperURL" to wallpaperUrl,
                        "adminUids" to adminUids,
                        "isPrivate" to privateCheck.isChecked
                    )
                    if (privateCheck.isChecked) updates["roomPin"] = pin
                    else updates["roomPin"] = ""
                    roomRef.update(updates).addOnSuccessListener {
                        Toast.makeText(this, "Group settings saved.", Toast.LENGTH_SHORT).show()
                        showRoomScreen(roomId, newName)
                    }.addOnFailureListener { error ->
                        Toast.makeText(this, "Save failed: ${error.localizedMessage}", Toast.LENGTH_LONG).show()
                    }
                }.show()
        }.addOnFailureListener { error ->
            Toast.makeText(this, "Could not open group settings: ${error.localizedMessage}", Toast.LENGTH_LONG).show()
        }
    }

    private fun sendRoomMessage(roomId: String, rawText: String) {
        val message = rawText.trim()
        if (message.isEmpty()) return
        val current = auth.currentUser ?: run {
            Toast.makeText(this, "Please sign in first.", Toast.LENGTH_SHORT).show()
            return
        }
        val db = FirebaseFirestore.getInstance()
        db.collection("users").document(current.uid).get()
            .addOnSuccessListener { profile ->
                val senderName = profile.getString("name")?.takeIf { it.isNotBlank() }
                    ?: current.displayName?.takeIf { it.isNotBlank() } ?: "LAKA User"
                val senderPublicUid = profile.getString("publicUid").orEmpty()
                val payload = hashMapOf<String, Any>(
                    "senderUid" to current.uid,
                    "senderName" to senderName,
                    "senderPublicUid" to senderPublicUid,
                    "text" to message,
                    "createdAt" to FieldValue.serverTimestamp()
                )
                db.collection("rooms").document(roomId).collection("messages")
                    .add(payload)
                    .addOnFailureListener { error ->
                        Toast.makeText(this, "Message not sent: ${error.localizedMessage}", Toast.LENGTH_LONG).show()
                    }
            }
            .addOnFailureListener { error ->
                Toast.makeText(this, "Could not load your profile: ${error.localizedMessage}", Toast.LENGTH_LONG).show()
            }
    }

    private fun showRoomMessageDialog(roomId: String, initialText: String = "") {
        val input = EditText(this).apply {
            hint = "Write a message..."
            setTextColor(-1)
            setHintTextColor(0xFFB9A9D5.toInt())
            setSingleLine(false)
            minLines = 2
            setText(initialText)
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Room Message")
            .setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Send") { _, _ ->
                val message = input.text.toString().trim()
                if (message.isNotEmpty()) sendRoomMessage(roomId, message)
            }
            .show()
    }

    private fun showMeScreen() {
        currentScreen = "SECTION"
        roomsListener?.remove()
        val current = auth.currentUser
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFFF3F2F7.toInt())
        }
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(92))
        }
        val brand = TextView(this).apply {
            text = "LãKã   ✦"
            textSize = 29f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(0xFF17121D.toInt())
            setPadding(0, dp(8), 0, dp(22))
        }
        content.addView(brand)

        val profileCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(18))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFFFFC900.toInt())
                cornerRadius = dp(24).toFloat()
            }
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val uidBadge = TextView(this).apply {
            text = "UID: Loading…  ▣"
            textSize = 13f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(-1)
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0x22FFFFFF)
                cornerRadius = dp(9).toFloat()
                setStroke(dp(1), 0xFFFFFFFF.toInt())
            }
            setOnClickListener {
                val uid = tag as? String ?: return@setOnClickListener
                val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Public UID", uid))
                Toast.makeText(this@MainActivity, "Public UID copied.", Toast.LENGTH_SHORT).show()
            }
        }
        top.addView(uidBadge, LinearLayout.LayoutParams(0, -2, 1f))
        val avatarWrap = FrameLayout(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(0xFFE9DFF5.toInt())
                setStroke(dp(2), -1)
            }
        }
        val avatarFallback = TextView(this).apply {
            text = current?.displayName?.firstOrNull()?.uppercase() ?: "U"
            textSize = 25f
            gravity = Gravity.CENTER
            setTextColor(0xFF3A235D.toInt())
        }
        val avatarImage = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
            clipToOutline = true
        }
        avatarWrap.addView(avatarFallback, FrameLayout.LayoutParams(-1, -1))
        avatarWrap.addView(avatarImage, FrameLayout.LayoutParams(-1, -1))
        top.addView(avatarWrap, LinearLayout.LayoutParams(dp(72), dp(72)).apply { marginStart = dp(12) })
        profileCard.addView(top)

        val percent = TextView(this).apply {
            text = "54%"
            textSize = 38f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(0xFF080808.toInt())
            setPadding(0, dp(8), 0, 0)
        }
        profileCard.addView(percent)
        val progress = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 54
            progressTintList = android.content.res.ColorStateList.valueOf(0xFF16120B.toInt())
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0x66805F00)
        }
        profileCard.addView(progress, LinearLayout.LayoutParams(-1, dp(5)))
        profileCard.addView(TextView(this).apply {
            text = "Complete your info to find better matches"
            textSize = 13f
            setTextColor(0xFF765B00.toInt())
            setPadding(0, dp(6), 0, dp(14))
        })
        profileCard.addView(Button(this).apply {
            text = "Edit"
            textSize = 16f
            setTextColor(-1)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFF050505.toInt())
                cornerRadius = dp(16).toFloat()
            }
            setOnClickListener { showMeEditDialog() }
        }, LinearLayout.LayoutParams(-1, dp(48)))
        content.addView(profileCard)

        val stats = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(14), dp(8), dp(14))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(-1)
                cornerRadius = dp(22).toFloat()
            }
        }
        val statViews = mutableMapOf<String, TextView>()
        listOf("Intimacy", "Fans", "Following").forEachIndexed { index, label ->
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
            }
            val number = TextView(this).apply {
                text = if (label == "Intimacy") "0" else "0"
                textSize = 22f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(0xFF111111.toInt())
            }
            statViews[label] = number
            col.addView(number)
            col.addView(TextView(this).apply {
                text = label
                textSize = 13f
                setTextColor(0xFF111111.toInt())
            })
            stats.addView(col, LinearLayout.LayoutParams(0, dp(62), 1f))
            if (index < 2) {
                stats.addView(View(this).apply { setBackgroundColor(0xFFECECEC.toInt()) },
                    LinearLayout.LayoutParams(dp(1), dp(30)))
            }
            col.setOnClickListener { showSection(label) }
        }
        content.addView(stats, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14); bottomMargin = dp(14) })

        val menuCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(-1)
                cornerRadius = dp(22).toFloat()
            }
            clipToOutline = true
        }
        val rows = listOf(
            Triple("♧", "Invite & Earn Coins", "Invite"),
            Triple("▣", "Wallet", "Wallet"),
            Triple("◇", "SVIP", "SVIP"),
            Triple("☆", "Level", "Level"),
            Triple("▤", "Store", "Store"),
            Triple("▢", "My Items", "My Items"),
            Triple("♡", "Couple", "Couple"),
            Triple("♧", "Friends", "Friends"),
            Triple("♜", "Family", "Family"),
            Triple("♙", "Medal", "Medal")
        )
        rows.forEachIndexed { index, row ->
            val line = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(18), 0, dp(14), 0)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    if (row.third == "Invite") {
                        val share = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(android.content.Intent.EXTRA_TEXT, "Join me on LAKA Voice Chat!")
                        }
                        startActivity(android.content.Intent.createChooser(share, "Invite friends"))
                    } else showSection(row.third)
                }
            }
            line.addView(TextView(this).apply {
                text = row.first
                textSize = 25f
                setTextColor(0xFF111111.toInt())
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(dp(48), dp(58)))
            line.addView(TextView(this).apply {
                text = row.second
                textSize = 16f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(0xFF111111.toInt())
            }, LinearLayout.LayoutParams(0, -1, 1f).apply { gravity = Gravity.CENTER_VERTICAL })
            val rightText = when (row.third) {
                "Wallet" -> "🪙 0  💎 0"
                "SVIP" -> "Get SVIP"
                "Level" -> "LV.1"
                else -> "›"
            }
            line.addView(TextView(this).apply {
                text = rightText
                textSize = 14f
                setTextColor(0xFF858585.toInt())
                gravity = Gravity.CENTER_VERTICAL
            })
            line.addView(TextView(this).apply {
                text = "›"
                textSize = 25f
                setTextColor(0xFF888888.toInt())
                setPadding(dp(8), 0, 0, 0)
            })
            menuCard.addView(line, LinearLayout.LayoutParams(-1, dp(60)))
            if (index < rows.lastIndex) menuCard.addView(View(this).apply {
                setBackgroundColor(0xFFEAEAEA.toInt())
            }, LinearLayout.LayoutParams(-1, dp(1)))
        }
        content.addView(menuCard)

        val settingsCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(-1)
                cornerRadius = dp(22).toFloat()
            }
            clipToOutline = true
        }
        listOf("Settings", "Feedback").forEachIndexed { index, label ->
            val line = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(18), 0, dp(18), 0)
                isClickable = true
                setOnClickListener { showSection(label) }
            }
            line.addView(TextView(this).apply {
                text = if (label == "Settings") "⚙" else "▤"
                textSize = 25f
                setTextColor(0xFF111111.toInt())
            }, LinearLayout.LayoutParams(dp(48), dp(58)).apply { gravity = Gravity.CENTER_VERTICAL })
            line.addView(TextView(this).apply {
                text = label
                textSize = 16f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(0xFF111111.toInt())
            }, LinearLayout.LayoutParams(0, -1, 1f).apply { gravity = Gravity.CENTER_VERTICAL })
            line.addView(TextView(this).apply { text = "›"; textSize = 25f; setTextColor(0xFF888888.toInt()) })
            settingsCard.addView(line, LinearLayout.LayoutParams(-1, dp(60)))
            if (index == 0) settingsCard.addView(View(this).apply {
                setBackgroundColor(0xFFEAEAEA.toInt())
            }, LinearLayout.LayoutParams(-1, dp(1)))
        }
        content.addView(settingsCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        content.addView(TextView(this).apply {
            text = "LAKA\nVoice Chat"
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(0xFFB8B8C0.toInt())
            setPadding(0, dp(28), 0, dp(18))
        })
        scroll.addView(content)
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(5), dp(5), dp(5), dp(5))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFF6A0DBB.toInt())
                cornerRadius = dp(36).toFloat()
            }
            elevation = dp(8).toFloat()
        }
        listOf("◉|Home", "▣|Discover", "✦|Event", "●|Messages", "●|Me").forEach { item ->
            val label = item.substringAfter('|')
            bottom.addView(TextView(this).apply {
                text = item.substringBefore('|') + "\n" + label
                textSize = 11f
                gravity = Gravity.CENTER
                setTextColor(if (label == "Me") -1 else 0xFFDCC8F4.toInt())
                setPadding(dp(2), dp(7), dp(2), dp(7))
                if (label == "Me") background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(0x33FFFFFF.toInt())
                    cornerRadius = dp(28).toFloat()
                    setStroke(dp(1), 0x99FFFFFF.toInt())
                }
                setOnClickListener {
                    when (label) {
                        "Home" -> showHomeScreen()
                        else -> showSection(label)
                    }
                }
            }, LinearLayout.LayoutParams(0, dp(58), 1f))
        }
        page.addView(bottom, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(18), dp(4), dp(18), dp(12))
        })
        setContentView(page)

        if (current != null) {
            FirebaseFirestore.getInstance().collection("users").document(current.uid).get()
                .addOnSuccessListener { profile ->
                    val publicUid = profile.getString("publicUid").orEmpty().ifBlank { "Not assigned" }
                    uidBadge.text = "UID: $publicUid  ▣"
                    uidBadge.tag = publicUid
                    val name = profile.getString("name")?.takeIf { it.isNotBlank() } ?: current.displayName ?: "LAKA User"
                    avatarFallback.text = name.firstOrNull()?.uppercase() ?: "U"
                    val photo = profile.getString("photoURL").orEmpty().ifBlank { profile.getString("photoUrl").orEmpty() }
                    if (photo.isNotBlank()) loadSeatPhoto(avatarImage, avatarFallback, photo)
                    statViews["Intimacy"]?.text = (profile.getLong("intimacy") ?: 0L).toString()
                    statViews["Fans"]?.text = (profile.getLong("fans") ?: 0L).toString()
                    statViews["Following"]?.text = (profile.getLong("following") ?: 0L).toString()
                }
                .addOnFailureListener {
                    uidBadge.text = "UID: Could not load"
                }
        }
    }

    private fun showMeEditDialog() {
        val current = auth.currentUser ?: return
        val db = FirebaseFirestore.getInstance()
        val nameInput = EditText(this).apply {
            hint = "Your name"
            setTextColor(0xFF111111.toInt())
            setHintTextColor(0xFF777777.toInt())
        }
        val bioInput = EditText(this).apply {
            hint = "About you"
            setTextColor(0xFF111111.toInt())
            setHintTextColor(0xFF777777.toInt())
        }
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), 0)
            addView(nameInput)
            addView(bioInput)
        }
        db.collection("users").document(current.uid).get().addOnSuccessListener { profile ->
            nameInput.setText(profile.getString("name") ?: current.displayName.orEmpty())
            bioInput.setText(profile.getString("bio").orEmpty())
            val dialog = android.app.AlertDialog.Builder(this)
                .setTitle("Edit Profile")
                .setView(fields)
                .setNeutralButton("Choose Profile Photo", null)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save") { _, _ ->
                    val name = nameInput.text.toString().trim()
                    val bio = bioInput.text.toString().trim()
                    if (name.isBlank()) {
                        Toast.makeText(this, "Name cannot be empty.", Toast.LENGTH_SHORT).show()
                        return@setPositiveButton
                    }
                    db.collection("users").document(current.uid).set(
                        mapOf("name" to name, "bio" to bio, "updatedAt" to FieldValue.serverTimestamp()),
                        com.google.firebase.firestore.SetOptions.merge()
                    ).addOnSuccessListener {
                        Toast.makeText(this, "Profile updated.", Toast.LENGTH_SHORT).show()
                        showMeScreen()
                    }.addOnFailureListener { error ->
                        Toast.makeText(this, "Profile update failed: ${error.localizedMessage}", Toast.LENGTH_LONG).show()
                    }
                }
                .create()
            dialog.setOnShowListener {
                dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                    dialog.dismiss()
                    val pick = android.content.Intent(android.content.Intent.ACTION_GET_CONTENT).apply {
                        type = "image/*"
                    }
                    startActivityForResult(android.content.Intent.createChooser(pick, "Select profile photo"), 702)
                }
            }
            dialog.show()
        }.addOnFailureListener {
            Toast.makeText(this, "Could not load profile.", Toast.LENGTH_LONG).show()
        }
    }

    private fun showSection(section: String) {
        if (section == "Me") {
            showMeScreen()
            return
        }
        currentScreen = "SECTION"
        roomsListener?.remove()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(18))
            setBackgroundColor(0xFF0B071C.toInt())
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(this).apply {
            text = section
            textSize = 24f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(yellow)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(Button(this).apply {
            text = "Home"
            setOnClickListener { showHomeScreen() }
        })
        root.addView(header)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(24), 0, 0)
        }
        when {
            section == "Settings" -> {
                body.addView(TextView(this).apply {
                    text = "Account & App Settings"
                    textSize = 19f
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    setTextColor(-1)
                })
                body.addView(TextView(this).apply {
                    text = "Manage your LAKA account. Signing out returns you to the login screen."
                    textSize = 14f
                    setTextColor(0xFFD9C9F5.toInt())
                    setPadding(0, dp(10), 0, dp(18))
                })
                body.addView(Button(this).apply {
                    text = "Log Out"
                    setTextColor(-1)
                    background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(0xFFB83263.toInt())
                        cornerRadius = dp(14).toFloat()
                    }
                    setOnClickListener {
                        android.app.AlertDialog.Builder(this@MainActivity)
                            .setTitle("Log Out")
                            .setMessage("Are you sure you want to log out of LAKA?")
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("Log Out") { _, _ ->
                                stopSeatHeartbeat()
                                currentRoomId?.let { clearMyRoomSeats(it) }
                                auth.signOut()
                                GoogleSignIn.getClient(this@MainActivity, GoogleSignInOptions.DEFAULT_SIGN_IN).signOut()
                                showLoginScreen()
                            }
                            .show()
                    }
                }, LinearLayout.LayoutParams(-1, dp(50)))
            }
            section == "Me" -> {
                val current = auth.currentUser
                body.addView(TextView(this).apply { text = "My Profile"; textSize = 20f; setTextColor(-1) })
                val profileText = TextView(this).apply { text = "Loading profile..."; textSize = 15f; setTextColor(0xFFD9C9F5.toInt()); setPadding(0, dp(12), 0, dp(18)) }
                body.addView(profileText)
                if (current != null) {
                    FirebaseFirestore.getInstance().collection("users").document(current.uid).get()
                        .addOnSuccessListener { snap ->
                            val profileName = snap.getString("name") ?: current.displayName ?: "LAKA User"
                            val publicUid = snap.getString("publicUid") ?: "Not assigned"
                            profileText.text = "Name: $profileName\\nPublic UID: $publicUid\\nAccount: Signed in"
                        }
                        .addOnFailureListener { profileText.text = "Name: ${current.displayName ?: "LAKA User"}\\nPublic UID: Could not load\\nAccount: Signed in" }
                } else profileText.text = "You are not signed in."
                body.addView(Button(this).apply { text = "Sign Out"; setOnClickListener {
                    auth.signOut()
                    GoogleSignIn.getClient(this@MainActivity, GoogleSignInOptions.DEFAULT_SIGN_IN).signOut()
                    showLoginScreen()
                } })
            }
            section == "Discover" || section == "Search" -> {
                body.addView(TextView(this).apply {
                    text = if (section == "Search") "Search people or rooms" else "Discover"
                    textSize = 19f
                    setTextColor(-1)
                })
                val query = EditText(this).apply {
                    hint = "Enter name, Public UID or Room ID"
                    setTextColor(-1)
                    setHintTextColor(0xFFB9A9D5.toInt())
                }
                body.addView(query, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
                body.addView(Button(this).apply {
                    text = "Search"
                    setOnClickListener {
                        val value = query.text.toString().trim()
                        Toast.makeText(this@MainActivity,
                            if (value.isEmpty()) "Enter a name, UID or Room ID." else "Search service is not connected yet.",
                            Toast.LENGTH_LONG).show()
                    }
                })
            }
            section == "Event" -> {
                body.addView(TextView(this).apply {
                    text = "LAKA SPECIAL EVENTS\n\nDiscover Exciting Events\nJoin the fun with LAKA Community!"
                    textSize = 19f
                    setTextColor(-1)
                    setPadding(dp(16), dp(22), dp(16), dp(22))
                    background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(0xFF38216C.toInt())
                        cornerRadius = dp(16).toFloat()
                    }
                })
                body.addView(TextView(this).apply {
                    text = "Events will appear here when they are published."
                    textSize = 14f
                    setTextColor(0xFFD9C9F5.toInt())
                    setPadding(0, dp(18), 0, 0)
                })
            }
            section == "Messages" -> {
                body.addView(TextView(this).apply {
                    text = "Messages"
                    textSize = 20f
                    setTextColor(-1)
                })
                body.addView(TextView(this).apply {
                    text = "Your conversations will appear here when chat is connected."
                    textSize = 14f
                    setTextColor(0xFFD9C9F5.toInt())
                    setPadding(0, dp(12), 0, 0)
                })
            }
            section == "Following" -> {
                body.addView(TextView(this).apply {
                    text = "Following Rooms"
                    textSize = 20f
                    setTextColor(-1)
                })
                body.addView(TextView(this).apply {
                    text = "Rooms from people you follow will appear here."
                    setTextColor(0xFFD9C9F5.toInt())
                    setPadding(0, dp(12), 0, 0)
                })
            }
            section == "Create Room" -> {
                body.addView(TextView(this).apply {
                    text = "Create Voice Room"
                    textSize = 20f
                    setTextColor(-1)
                })
                body.addView(TextView(this).apply {
                    text = "Room creation is not connected in this Android build yet."
                    textSize = 14f
                    setTextColor(0xFFD9C9F5.toInt())
                    setPadding(0, dp(12), 0, 0)
                })
            }
            section.startsWith("Room:") -> {
                body.addView(TextView(this).apply {
                    text = section
                    textSize = 20f
                    setTextColor(-1)
                })
                body.addView(TextView(this).apply {
                    text = "Voice connection is not available in this build yet. LiveKit room joining still needs to be implemented."
                    textSize = 14f
                    setTextColor(0xFFFFD2A8.toInt())
                    setPadding(0, dp(12), 0, 0)
                })
            }
            else -> {
                body.addView(TextView(this).apply {
                    text = section
                    textSize = 20f
                    setTextColor(-1)
                })
                body.addView(TextView(this).apply {
                    text = "This section is being prepared."
                    setTextColor(0xFFD9C9F5.toInt())
                    setPadding(0, dp(12), 0, 0)
                })
            }
        }
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(8), dp(4), dp(8))
            setBackgroundColor(0xFF100A27.toInt())
        }
        listOf("⌂|Home", "⌕|Discover", "✦|Event", "✉|Messages", "◉|Me").forEach { item ->
            bottom.addView(TextView(this).apply {
                text = item.replace("|", "\\n")
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(if (item.endsWith(section)) yellow else 0xFFD9C9F5.toInt())
                setPadding(dp(2), dp(6), dp(2), dp(6))
                setOnClickListener {
                    val destination = item.substringAfter('|').trim()
                    if (destination == "Home") showHomeScreen() else showSection(destination)
                }
            }, LinearLayout.LayoutParams(0, dp(54), 1f))
        }
        root.addView(bottom)
        setContentView(root)
    }

    private fun connectLiveKitRoom(roomId: String, roomName: String, pin: String) {
        val user = auth.currentUser ?: run {
            Toast.makeText(this, "Please sign in before joining voice.", Toast.LENGTH_LONG).show()
            return
        }
        disconnectLiveKitRoom()
        Toast.makeText(this, "Connecting to voice room...", Toast.LENGTH_SHORT).show()
        user.getIdToken(false).addOnSuccessListener { tokenResult ->
            val firebaseIdToken = tokenResult.token
            if (firebaseIdToken.isNullOrBlank()) {
                Toast.makeText(this, "Could not verify your account for voice.", Toast.LENGTH_LONG).show()
                return@addOnSuccessListener
            }
            liveKitScope.launch {
                try {
                    val response = withContext(Dispatchers.IO) {
                        val connection = (URL("$liveKitTokenServer/token").openConnection() as HttpURLConnection).apply {
                            requestMethod = "POST"
                            connectTimeout = 15000
                            readTimeout = 15000
                            doOutput = true
                            setRequestProperty("Content-Type", "application/json")
                            setRequestProperty("Authorization", "Bearer $firebaseIdToken")
                        }
                        try {
                            val body = JSONObject().put("roomName", roomName).put("roomId", roomId).put("pin", pin).toString()
                            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                            val code = connection.responseCode
                            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                            val json = JSONObject(text.ifBlank { "{}" })
                            if (code !in 200..299) throw IllegalStateException(json.optString("error").ifBlank { "Voice token request failed (HTTP $code)." })
                            json
                        } finally { connection.disconnect() }
                    }
                    val serverUrl = response.optString("serverUrl").ifBlank { response.optString("url") }.ifBlank { response.optString("livekitUrl") }
                    val accessToken = response.optString("token")
                    if (serverUrl.isBlank() || accessToken.isBlank()) throw IllegalStateException("Voice server response is missing the LiveKit URL or token.")
                    if (currentScreen != "ROOM" || currentRoomId != roomId) return@launch
                    val room = LiveKit.create(applicationContext)
                    liveKitRoom = room
                    room.connect(serverUrl, accessToken)
                    if (currentScreen != "ROOM" || currentRoomId != roomId) {
                        room.disconnect(); room.release()
                        if (liveKitRoom === room) liveKitRoom = null
                        return@launch
                    }
                    Toast.makeText(this@MainActivity, "Voice connected. Take a seat, then turn on your mic.", Toast.LENGTH_LONG).show()
                } catch (error: Exception) {
                    liveKitRoom?.disconnect(); liveKitRoom?.release(); liveKitRoom = null; liveKitMicEnabled = false
                    if (currentScreen == "ROOM" && currentRoomId == roomId) Toast.makeText(this@MainActivity, "Voice connection failed: ${error.localizedMessage ?: "Check internet and voice server."}", Toast.LENGTH_LONG).show()
                }
            }
        }.addOnFailureListener { error -> Toast.makeText(this, "Account verification failed: ${error.localizedMessage}", Toast.LENGTH_LONG).show() }
    }

    private fun toggleLiveKitMic() {
        val user = auth.currentUser ?: return
        val roomId = currentRoomId ?: return
        val room = liveKitRoom ?: run { Toast.makeText(this, "Voice room is still connecting. Please wait.", Toast.LENGTH_SHORT).show(); return }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), liveKitPermissionRequest); return
        }
        FirebaseFirestore.getInstance().collection("rooms").document(roomId).collection("seats")
            .whereEqualTo("occupiedBy", user.uid).limit(1).get()
            .addOnSuccessListener { seats ->
                if (seats.isEmpty) { Toast.makeText(this, "Please take a seat before turning on your microphone.", Toast.LENGTH_LONG).show(); return@addOnSuccessListener }
                liveKitScope.launch {
                    try {
                        val enable = !liveKitMicEnabled
                        val changed = room.localParticipant.setMicrophoneEnabled(enable)
                        if (changed) { liveKitMicEnabled = enable; Toast.makeText(this@MainActivity, if (enable) "Microphone ON" else "Microphone OFF", Toast.LENGTH_SHORT).show() }
                        else Toast.makeText(this@MainActivity, "Could not change microphone state.", Toast.LENGTH_LONG).show()
                    } catch (error: Exception) { Toast.makeText(this@MainActivity, "Microphone error: ${error.localizedMessage}", Toast.LENGTH_LONG).show() }
                }
            }.addOnFailureListener { error -> Toast.makeText(this, "Could not verify your seat: ${error.localizedMessage}", Toast.LENGTH_LONG).show() }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == liveKitPermissionRequest) {
            if (grantResults.isNotEmpty() && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) toggleLiveKitMic()
            else Toast.makeText(this, "Microphone permission is required to speak in the room.", Toast.LENGTH_LONG).show()
        }
    }

    private fun disconnectLiveKitRoom() {
        val room = liveKitRoom; liveKitRoom = null; liveKitMicEnabled = false
        if (room != null) { room.disconnect(); room.release() }
    }

    override fun onDestroy() {
        disconnectLiveKitRoom()
        liveKitScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        super.onDestroy()
    }

    override fun onPause() {
        stopSeatHeartbeat()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (currentScreen == "ROOM" && currentRoomId != null) startSeatHeartbeat()
    }

    override fun onBackPressed() {
        when (currentScreen) {
            "ROOM", "SECTION" -> showHomeScreen()
            "HOME" -> {
                roomsListener?.remove()
                roomsListener = null
                seatListener?.remove()
                seatListener = null
                stopSeatHeartbeat()
                finish()
            }
            "LOGIN" -> finish()
            else -> finish()
        }
    }

    private fun googleLogin() {
        status.text = "Opening Google sign-in..."
        try {
            val options = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
                .requestIdToken(getString(R.string.default_web_client_id))
                .requestEmail().build()
            startActivityForResult(GoogleSignIn.getClient(this, options).signInIntent, googleRequest)
        } catch (e: Exception) {
            status.text = "Could not start Google sign-in: ${e.localizedMessage ?: e.javaClass.simpleName}"
        }
    }

    @Deprecated("Google sign-in result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 702) {
            if (resultCode == RESULT_OK && data?.data != null) saveProfilePhoto(data.data!!)
            return
        }
        if (requestCode == 703 || requestCode == 704) {
            if (resultCode == RESULT_OK && data?.data != null) saveGroupImage(data.data!!, if (requestCode == 703) "photoURL" else "wallpaperURL")
            return
        }
        if (requestCode != googleRequest) return
        try {
            val account = GoogleSignIn.getSignedInAccountFromIntent(data).getResult(ApiException::class.java)
            val token = account.idToken
            if (token.isNullOrBlank()) {
                status.text = "Google ID token was not returned. Check Firebase SHA-1 and OAuth settings."
                return
            }
            status.text = "Verifying Google account..."
            val credential = GoogleAuthProvider.getCredential(token, null)
            auth.signInWithCredential(credential).addOnCompleteListener { task ->
                if (task.isSuccessful) showHomeScreen()
                else status.text = "Firebase sign-in failed: ${task.exception?.localizedMessage ?: "Unknown error"}"
            }
        } catch (e: ApiException) {
            status.text = "Google sign-in failed (code ${e.statusCode}): ${e.localizedMessage ?: "Please try again"}"
        } catch (e: Exception) {
            status.text = "Google sign-in failed: ${e.localizedMessage ?: e.javaClass.simpleName}"
        }
    }

    private fun saveGroupImage(uri: android.net.Uri, field: String) {
        val roomId = pendingGroupImageRoomId ?: currentRoomId
        val current = auth.currentUser
        if (roomId.isNullOrBlank() || current == null) return
        FirebaseFirestore.getInstance().collection("rooms").document(roomId).get()
            .addOnSuccessListener { room ->
                val ownerUid = room.getString("ownerUid").orEmpty().ifBlank { room.getString("createdBy").orEmpty() }
                if (ownerUid != current.uid) {
                    Toast.makeText(this, "Only the group owner can change group images.", Toast.LENGTH_LONG).show()
                    return@addOnSuccessListener
                }
                Thread {
                    try {
                        val source = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                            ?: throw IllegalStateException("Could not read selected image.")
                        val scale = minOf(1f, 640f / maxOf(source.width, source.height).toFloat())
                        val resized = Bitmap.createScaledBitmap(
                            source,
                            (source.width * scale).toInt().coerceAtLeast(1),
                            (source.height * scale).toInt().coerceAtLeast(1),
                            true
                        )
                        if (resized !== source) source.recycle()
                        val output = ByteArrayOutputStream()
                        var quality = 78
                        do {
                            output.reset()
                            resized.compress(Bitmap.CompressFormat.JPEG, quality, output)
                            quality -= 8
                        } while (output.size() > 220_000 && quality >= 38)
                        resized.recycle()
                        if (output.size() > 220_000) throw IllegalStateException("Image is too large. Choose another image.")
                        val imageData = "data:image/jpeg;base64," + Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
                        runOnUiThread {
                            FirebaseFirestore.getInstance().collection("rooms").document(roomId)
                                .update(field, imageData, "updatedAt", FieldValue.serverTimestamp())
                                .addOnSuccessListener {
                                    Toast.makeText(this, if (field == "photoURL") "Group photo saved." else "Room wallpaper saved.", Toast.LENGTH_LONG).show()
                                    showRoomScreen(roomId, room.getString("name") ?: "LAKA")
                                }
                                .addOnFailureListener { error ->
                                    Toast.makeText(this, "Image save failed: ${error.localizedMessage}", Toast.LENGTH_LONG).show()
                                }
                        }
                    } catch (error: Exception) {
                        runOnUiThread {
                            Toast.makeText(this, "Image error: ${error.localizedMessage}", Toast.LENGTH_LONG).show()
                        }
                    }
                }.start()
            }
            .addOnFailureListener { error ->
                Toast.makeText(this, "Could not verify group owner: ${error.localizedMessage}", Toast.LENGTH_LONG).show()
            }
    }

    private fun saveProfilePhoto(uri: android.net.Uri) {
        val current = auth.currentUser ?: return
        Toast.makeText(this, "Preparing profile photo...", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val source = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                    ?: throw IllegalStateException("Could not read selected image.")
                var width = source.width
                var height = source.height
                val scale = minOf(1f, 640f / maxOf(width, height).toFloat())
                width = (width * scale).toInt().coerceAtLeast(1)
                height = (height * scale).toInt().coerceAtLeast(1)
                val resized = Bitmap.createScaledBitmap(source, width, height, true)
                if (resized !== source) source.recycle()
                val output = ByteArrayOutputStream()
                var quality = 82
                do {
                    output.reset()
                    resized.compress(Bitmap.CompressFormat.JPEG, quality, output)
                    quality -= 8
                } while (output.size() > 480_000 && quality >= 42)
                resized.recycle()
                if (output.size() > 480_000) throw IllegalStateException("Photo is too large. Choose a smaller image.")
                val photoData = "data:image/jpeg;base64," + Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
                runOnUiThread {
                    FirebaseFirestore.getInstance().collection("users").document(current.uid).set(
                        mapOf("photoURL" to photoData, "updatedAt" to FieldValue.serverTimestamp()),
                        com.google.firebase.firestore.SetOptions.merge()
                    ).addOnSuccessListener {
                        Toast.makeText(this, "Profile photo saved.", Toast.LENGTH_LONG).show()
                        showMeScreen()
                    }.addOnFailureListener { error ->
                        Toast.makeText(this, "Photo save failed: ${error.localizedMessage}", Toast.LENGTH_LONG).show()
                    }
                }
            } catch (error: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "Photo error: ${error.localizedMessage}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun sendOtp() {
        val number = phone.text.toString().trim()
        if (!number.startsWith("+") || number.length < 8) {
            status.text = "Enter a valid phone number with country code, e.g. +966..."
            return
        }
        val options = PhoneAuthOptions.newBuilder(auth).setPhoneNumber(number)
            .setTimeout(60L, TimeUnit.SECONDS).setActivity(this)
            .setCallbacks(object : PhoneAuthProvider.OnVerificationStateChangedCallbacks() {
                override fun onVerificationCompleted(credential: com.google.firebase.auth.PhoneAuthCredential) {
                    auth.signInWithCredential(credential).addOnCompleteListener {
                        if (it.isSuccessful) showHomeScreen()
                        else status.text = "Sign-in failed: ${it.exception?.localizedMessage}"
                    }
                }
                override fun onVerificationFailed(e: com.google.firebase.FirebaseException) {
                    status.text = "Could not send verification code: ${e.localizedMessage}"
                }
                override fun onCodeSent(id: String, token: PhoneAuthProvider.ForceResendingToken) {
                    verificationId = id
                    status.text = "Verification code sent"
                }
            }).build()
        PhoneAuthProvider.verifyPhoneNumber(options)
        status.text = "Requesting verification code..."
    }

    private fun verifyOtp() {
        val id = verificationId
        val code = otp.text.toString().trim()
        if (id == null || code.length != 6) {
            status.text = "Request a code first, then enter the 6-digit code"
            return
        }
        auth.signInWithCredential(PhoneAuthProvider.getCredential(id, code)).addOnCompleteListener {
            if (it.isSuccessful) showHomeScreen()
            else status.text = "Invalid code or sign-in failed: ${it.exception?.localizedMessage}"
        }
    }
}