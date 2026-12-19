package org.example.filltarget

import android.app.Activity
import android.os.Bundle
import android.widget.Button
import android.widget.TextView

/** One card form: number, expiry and code. The button only shows a line of text: nothing is sent or stored. */
class CardActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_card)
        val result = findViewById<TextView>(R.id.card_result)
        findViewById<Button>(R.id.card_done).setOnClickListener { result.setText(R.string.card_done_shown) }
    }
}
