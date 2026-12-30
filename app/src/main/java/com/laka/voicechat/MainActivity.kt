package com.laka.voicechat

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.widget.*
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.PhoneAuthOptions
import com.google.firebase.auth.PhoneAuthProvider
import java.util.concurrent.TimeUnit

class MainActivity : Activity() {
    private lateinit var auth: FirebaseAuth
    private lateinit var phone: EditText
    private lateinit var otp: EditText
    private lateinit var status: TextView
    private var verificationId: String? = null
    private val yellow = 0xFFFFD400.toInt()
    private val dark = 0xFF151515.toInt()
    private val googleRequest = 701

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

    private fun showHomeScreen() {
        val user = auth.currentUser
        val root = baseLayout()
        addHeading(root)
        root.addView(Space(this), LinearLayout.LayoutParams(1, 34))
        root.addView(TextView(this).apply {
            text = "Welcome!"
            textSize = 26f
            setTextColor(yellow)
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, -2))
        root.addView(TextView(this).apply {
            text = user?.displayName?.takeIf { it.isNotBlank() }
                ?: user?.phoneNumber
                ?: "LAKA Member"
            textSize = 16f
            setTextColor(-1)
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 12 })
        root.addView(Space(this), LinearLayout.LayoutParams(1, 28))
        root.addView(TextView(this).apply {
            text = "You are signed in successfully."
            textSize = 17f
            setTextColor(0xFFE0E0E0.toInt())
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, -2))
        root.addView(TextView(this).apply {
            text = "Voice rooms and chat features are not yet available in this build."
            textSize = 14f
            setTextColor(0xFFBBBBBB.toInt())
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 18 })
        root.addView(Button(this).apply {
            text = "Sign out"
            setOnClickListener {
                auth.signOut()
                GoogleSignIn.getClient(this@MainActivity,
                    GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN).build()
                ).signOut().addOnCompleteListener {
                    showLoginScreen()
                }
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 32 })
        setContentView(root)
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