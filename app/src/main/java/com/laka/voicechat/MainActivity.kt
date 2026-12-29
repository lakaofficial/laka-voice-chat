package com.laka.voicechat

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.PhoneAuthOptions
import com.google.firebase.auth.PhoneAuthProvider
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {
    private lateinit var auth: FirebaseAuth
    private lateinit var phone: EditText
    private lateinit var otp: EditText
    private var verificationId: String? = null
    private lateinit var status: TextView
    private val yellow = 0xFFFFD400.toInt()
    private val dark = 0xFF151515.toInt()
    private val googleRequest = 701

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        auth = FirebaseAuth.getInstance()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(28, 48, 28, 24)
            setBackgroundColor(dark)
        }
        val heading = TextView(this).apply {
            text = "LAKA VOICE CHAT"
            textSize = 28f
            setTextColor(yellow)
            gravity = Gravity.CENTER
        }
        root.addView(heading, LinearLayout.LayoutParams(-1, -2))
        val subtitle = TextView(this).apply {
            text = "নিরাপদে লগইন করুন"
            textSize = 16f
            setTextColor(-1)
            gravity = Gravity.CENTER
        }
        root.addView(subtitle)
        val google = Button(this).apply {
            text = "Google দিয়ে লগইন"
            setOnClickListener { googleLogin() }
        }
        root.addView(google, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 32 })
        phone = EditText(this).apply {
            hint = "ফোন নম্বর (+966...)"
            setTextColor(-1); setHintTextColor(0xFFBBBBBB.toInt())
            inputType = 3
        }
        root.addView(phone, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 22 })
        val send = Button(this).apply {
            text = "OTP পাঠাও"
            setOnClickListener { sendOtp() }
        }
        root.addView(send, LinearLayout.LayoutParams(-1, -2))
        otp = EditText(this).apply {
            hint = "৬ সংখ্যার OTP"
            setTextColor(-1); setHintTextColor(0xFFBBBBBB.toInt())
            inputType = 2
        }
        root.addView(otp, LinearLayout.LayoutParams(-1, -2))
        val verify = Button(this).apply {
            text = "OTP যাচাই করে লগইন"
            setOnClickListener { verifyOtp() }
        }
        root.addView(verify, LinearLayout.LayoutParams(-1, -2))
        status = TextView(this).apply {
            setTextColor(yellow); textSize = 14f; gravity = Gravity.CENTER
        }
        root.addView(status, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 18 })
        setContentView(root)
        auth.currentUser?.let { status.text = "লগইন হয়েছে: ${it.phoneNumber ?: it.email ?: "Google account"}" }
    }

    private fun googleLogin() {
        val options = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestIdToken(getString(R.string.default_web_client_id))
            .requestEmail().build()
        startActivityForResult(GoogleSignIn.getClient(this, options).signInIntent, googleRequest)
    }

    @Deprecated("Google sign-in result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == googleRequest && resultCode == Activity.RESULT_OK) {
            try {
                val account = GoogleSignIn.getSignedInAccountFromIntent(data).getResult(ApiException::class.java)
                val credential = GoogleAuthProvider.getCredential(account.idToken, null)
                auth.signInWithCredential(credential).addOnCompleteListener {
                    status.text = if (it.isSuccessful) "Google লগইন সফল" else "লগইন হয়নি: ${it.exception?.localizedMessage}"
                }
            } catch (e: Exception) { status.text = "Google লগইন বাতিল বা ব্যর্থ হয়েছে" }
        }
    }

    private fun sendOtp() {
        val number = phone.text.toString().trim()
        if (!number.startsWith("+") || number.length < 8) {
            status.text = "দেশের কোডসহ নম্বর লিখুন, যেমন +966..."
            return
        }
        val options = PhoneAuthOptions.newBuilder(auth).setPhoneNumber(number)
            .setTimeout(60L, TimeUnit.SECONDS).setActivity(this)
            .setCallbacks(object : PhoneAuthProvider.OnVerificationStateChangedCallbacks() {
                override fun onVerificationCompleted(credential: com.google.firebase.auth.PhoneAuthCredential) {
                    auth.signInWithCredential(credential).addOnCompleteListener {
                        status.text = if (it.isSuccessful) "ফোন লগইন সফল" else "লগইন ব্যর্থ"
                    }
                }
                override fun onVerificationFailed(e: com.google.firebase.FirebaseException) {
                    status.text = "OTP পাঠানো যায়নি: ${e.localizedMessage}"
                }
                override fun onCodeSent(id: String, token: PhoneAuthProvider.ForceResendingToken) {
                    verificationId = id
                    status.text = "OTP পাঠানো হয়েছে"
                }
            }).build()
        PhoneAuthProvider.verifyPhoneNumber(options)
        status.text = "OTP পাঠানোর অনুরোধ করা হয়েছে..."
    }

    private fun verifyOtp() {
        val id = verificationId
        val code = otp.text.toString().trim()
        if (id == null || code.length != 6) {
            status.text = "আগে OTP নিন, তারপর ৬ সংখ্যার কোড লিখুন"
            return
        }
        auth.signInWithCredential(PhoneAuthProvider.getCredential(id, code)).addOnCompleteListener {
            status.text = if (it.isSuccessful) "ফোন লগইন সফল" else "ভুল OTP বা লগইন ব্যর্থ"
        }
    }
}
