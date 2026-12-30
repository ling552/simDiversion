package io.github.ling552.simdiversion

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.ling552.simdiversion.ui.AppRoot
import io.github.ling552.simdiversion.ui.MainViewModel
import io.github.ling552.simdiversion.ui.SimDiversionTheme

class MainActivity : ComponentActivity() {

    private val vm: MainViewModel by lazy { ViewModelProvider(this)[MainViewModel::class.java] }

    private val phonePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            vm.onPhonePermission(granted)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val state by vm.uiState.collectAsStateWithLifecycle()
            SimDiversionTheme {
                AppRoot(
                    vm = vm,
                    state = state,
                    onRequestPhonePermission = {
                        phonePermissionLauncher.launch(Manifest.permission.READ_PHONE_STATE)
                    },
                )
            }
        }
        val granted = checkSelfPermission(Manifest.permission.READ_PHONE_STATE) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            vm.onPhonePermission(true)
        } else {
            phonePermissionLauncher.launch(Manifest.permission.READ_PHONE_STATE)
        }
    }

    override fun onResume() {
        super.onResume()
        vm.refresh()
    }
}
