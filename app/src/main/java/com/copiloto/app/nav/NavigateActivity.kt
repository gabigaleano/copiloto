package com.copiloto.app.nav

import android.app.Activity
import android.os.Bundle

/** Invisible target of the home-screen shortcuts ("Ir a Casa"): start navigating and leave. */
class NavigateActivity : Activity() {
    companion object { const val EXTRA_ADDRESS = "address" }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent.getStringExtra(EXTRA_ADDRESS)?.takeIf { it.isNotBlank() }?.let { Navigator.go(this, it) }
        finish()
    }
}
