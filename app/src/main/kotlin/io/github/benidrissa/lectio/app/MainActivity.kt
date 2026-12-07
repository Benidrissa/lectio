package io.github.benidrissa.lectio.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.benidrissa.lectio.ui.LectioTheme

/** Placeholder until the navigation is wired. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            LectioTheme {
                Text("Lectio", modifier = Modifier.padding(24.dp))
            }
        }
    }
}
