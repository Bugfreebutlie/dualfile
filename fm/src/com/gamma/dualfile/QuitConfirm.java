package com.gamma.dualfile;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.Toast;

/**
 * 「× 退出软件」按钮的两段确认。
 *
 * 为什么不弹 AlertDialog：下屏的弹窗是另一个窗口，手柄按键必须靠弹窗自己的
 * OnKeyListener 才收得到（4K 说明框就是这么绕过去的），再加一个确认框就得再维护一套
 * 焦点/按键逻辑；而且控制台本来就是触摸 + 手柄两用。所以直接把确认做在按钮自己身上：
 *
 *   第一下 → 按钮变红字「再按一次 · 确认退出」，3.5 秒内有效
 *   第二下 → 真的退出（回调 onConfirmed）
 *   超时没再按 → 自动恢复原样，绝不会误退
 *
 * 和「再按一次返回退出应用」是同一套手感，用户已经熟了。
 */
final class QuitConfirm {

    private static final String TAG = "DualPlayer";
    private static final long WINDOW_MS = 3500;

    private QuitConfirm() {
    }

    /**
     * 把普通按钮包成两段确认的退出键。
     *
     * @param btn         要改造的按钮
     * @param label       平时显示的文案（超时/点空以后恢复成它）
     * @param onConfirmed 第二下按完才执行
     */
    static void wrap(final Button btn, final String label, final Runnable onConfirmed) {
        final Handler h = new Handler(Looper.getMainLooper());
        final boolean[] armed = {false};
        final int normalColor = btn.getCurrentTextColor();

        final Runnable disarm = new Runnable() {
            @Override
            public void run() {
                if (!armed[0]) return;
                armed[0] = false;
                btn.setText(label);
                btn.setTextColor(normalColor);
                Log.i(TAG, "quit confirm timeout -> disarmed");
            }
        };

        btn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!armed[0]) {
                    armed[0] = true;
                    h.removeCallbacks(disarm);
                    btn.setText(L.t("再按一次 · 确认退出"));
                    btn.setTextColor(0xFFFFC2C2);
                    h.postDelayed(disarm, WINDOW_MS);
                    // 用按钮自己的 Context（下屏 BottomActivity），Toast 才会出现在下屏
                    Toast.makeText(v.getContext(),
                            L.t("再按一下彻底退出软件（3 秒内有效）"), Toast.LENGTH_SHORT).show();
                    Log.i(TAG, "quit button armed");
                    return;
                }
                h.removeCallbacks(disarm);
                armed[0] = false;
                Log.i(TAG, "quit button confirmed -> exit app");
                onConfirmed.run();
            }
        });
    }
}
