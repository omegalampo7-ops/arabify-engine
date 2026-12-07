package com.omega.fixture.binding;

import android.app.Activity;
import android.os.Bundle;
import android.widget.Button;
import android.widget.TextView;

/**
 * A fixture activity, not a game: it does what a game's UI layer does with an input binding.
 *
 * The string table holds "[interact] Open the door". The label the player reads has the token replaced by an icon,
 * and the token itself is never translated - if the Arabic build turned it into Arabic text, the swap below finds
 * nothing and the button shows the raw token, which is the failure this fixture exists to catch.
 */
public class BindingActivity extends Activity {

    static final String BINDING_TOKEN = "[interact]";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_binding);
        Button button = findViewById(R.id.binding_button);
        TextView result = findViewById(R.id.binding_result);
        String label = getString(R.string.binding_button_label);
        boolean bindingPresent = label.contains(BINDING_TOKEN);
        // The swap a game's UI layer performs: token out, icon in. The token stays in the resource either way.
        button.setText(label.replace(BINDING_TOKEN, "\uD83D\uDC46"));
        button.setOnClickListener(v -> result.setText(
                bindingPresent ? R.string.binding_result_fired : R.string.binding_result_idle));
    }
}
