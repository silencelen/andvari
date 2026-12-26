package org.example.filltarget

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.TextView

/**
 * One sign-in form. Its button only shows a line of text: nothing is sent or stored. A second button opens the card
 * form ([CardActivity]), a screen of its own so each screen holds one form.
 */
class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        val result = findViewById<TextView>(R.id.result)
        findViewById<Button>(R.id.sign_in).setOnClickListener { result.setText(R.string.signed_in) }
        findViewById<Button>(R.id.open_card).setOnClickListener { startActivity(Intent(this, CardActivity::class.java)) }
    }
}
