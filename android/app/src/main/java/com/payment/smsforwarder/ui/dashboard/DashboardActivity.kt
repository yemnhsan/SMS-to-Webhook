package com.payment.smsforwarder.ui.dashboard

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.payment.smsforwarder.GatewayApp
import com.payment.smsforwarder.R
import com.payment.smsforwarder.databinding.ActivityDashboardBinding
import com.payment.smsforwarder.util.SecurityGuard

class DashboardActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDashboardBinding
    private var activeTabId: Int = R.id.nav_home

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { /* results reflected on next refresh */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as GatewayApp
        SecurityGuard.applyScreenSecurity(this, app.secureSettings.screenSecurityEnabled)

        binding = ActivityDashboardBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)

        app.inboxRepository.observeUnreadCount().observe(this) { unread ->
            val count = unread ?: 0
            val badge = binding.bottomNav.getOrCreateBadge(R.id.nav_inbox)
            badge.isVisible = count > 0
            badge.number = count
        }

        binding.bottomNav.setOnItemSelectedListener { item ->
            showTab(item.itemId)
            true
        }

        if (savedInstanceState == null) {
            showTab(R.id.nav_home)
        } else {
            activeTabId = savedInstanceState.getInt(KEY_ACTIVE_TAB, R.id.nav_home)
            updateToolbarTitle(activeTabId)
        }

        requestNeededPermissions()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_ACTIVE_TAB, activeTabId)
    }

    override fun onResume() {
        super.onResume()
        val app = application as GatewayApp
        SecurityGuard.applyScreenSecurity(this, app.secureSettings.screenSecurityEnabled)
        app.connectionState.refreshFromSettings()
        SecurityGuard.ensureUnlocked(
            activity = this,
            settings = app.secureSettings,
            onUnlocked = { /* unlocked */ }
        )
    }

    fun selectTab(tabId: Int) {
        binding.bottomNav.selectedItemId = tabId
    }

    private fun showTab(tabId: Int) {
        activeTabId = tabId
        val tag = "tab_$tabId"
        val existing = supportFragmentManager.findFragmentByTag(tag)
        val fragment: Fragment = existing ?: when (tabId) {
            R.id.nav_payments -> PaymentsFragment()
            R.id.nav_inbox -> WebInboxFragment()
            R.id.nav_settings -> SettingsHubFragment()
            else -> HomeFragment()
        }
        supportFragmentManager.beginTransaction()
            .replace(R.id.navHostContainer, fragment, tag)
            .commit()
        updateToolbarTitle(tabId)
    }

    private fun updateToolbarTitle(tabId: Int) {
        binding.toolbar.title = when (tabId) {
            R.id.nav_payments -> "Payment SMS Webhook"
            R.id.nav_inbox -> "Website Form Inbox"
            R.id.nav_settings -> "Settings"
            else -> getString(R.string.app_name)
        }
    }

    private fun requestNeededPermissions() {
        val needed = mutableListOf(
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.READ_SMS
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            needed += Manifest.permission.POST_NOTIFICATIONS
        }
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    companion object {
        private const val KEY_ACTIVE_TAB = "active_tab"
    }
}
