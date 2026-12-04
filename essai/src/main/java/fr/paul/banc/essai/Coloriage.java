package fr.paul.banc.essai;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.TextView;

/** Un seul écran, sans rien qui puisse planter : un grand texte noir sur fond blanc, facile à lire en capture (OCR). */
public class Coloriage extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        TextView t = new TextView(this);
        t.setText("COLORIAGE\n\nappli d'essai du banc");
        t.setTextSize(32);
        t.setTextColor(Color.BLACK);
        t.setBackgroundColor(Color.WHITE);
        t.setGravity(Gravity.CENTER);
        setContentView(t);
    }
}
