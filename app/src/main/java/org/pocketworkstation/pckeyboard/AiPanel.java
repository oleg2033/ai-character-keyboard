package org.pocketworkstation.pckeyboard;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.InputType;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Верхняя панель AI CHAT: быстрые вставки, шаблоны действий, плашки имён
 * и плашка буфера обмена. Клавиатура при этом не меняется.
 */
public class AiPanel {

    private static final String TAG = "vKeyboard";

    private static final String[] QUICK_INSERTS = new String[] {
            "*", "(", ")", "((OOC: ))", "• • •", "«спустя некоторое время»", "—"
    };

    /** Шаблоны действий для ролевых сцен: вставка в один тап. */
    private static final String[] ACTION_TEMPLATES = new String[] {
            "*улыбнулся*", "*вздохнул*", "*покраснел*", "*кивнул*",
            "*засмеялся*", "*нахмурился*", "*усмехнулся*", "*пожал плечами*",
            "*обнял*", "*отвернулся*"
    };

    private final LatinIME mService;
    private final View mRootView;
    private PredictiveDictionary mDict;
    private final LinearLayout mQuickRow;
    private final LinearLayout mActionRow;
    private final LinearLayout mPinnedRow;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final ClipboardManager mClipboard;
    private final ClipboardManager.OnPrimaryClipChangedListener mClipListener;
    private final float mDensity;

    public AiPanel(LatinIME service, View root, Suggest suggest) {
        mService = service;
        mRootView = root;
        mDict = suggest != null ? suggest.getDictionary() : null;
        mDensity = service.getResources().getDisplayMetrics().density;
        mQuickRow = (LinearLayout) root.findViewById(R.id.quickRow);
        mActionRow = (LinearLayout) root.findViewById(R.id.actionRow);
        mPinnedRow = (LinearLayout) root.findViewById(R.id.pinnedRow);

        ClipboardManager cm = null;
        try {
            cm = (ClipboardManager) service.getSystemService(Context.CLIPBOARD_SERVICE);
        } catch (Exception e) {
            Log.w(TAG, "AiPanel: clipboard service unavailable", e);
        }
        mClipboard = cm;
        mClipListener = new ClipboardManager.OnPrimaryClipChangedListener() {
            @Override
            public void onPrimaryClipChanged() {
                mHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        syncClipboard();
                    }
                });
            }
        };
        if (mClipboard != null) {
            try {
                mClipboard.addPrimaryClipChangedListener(mClipListener);
            } catch (Exception e) {
                Log.w(TAG, "AiPanel: clipboard listener not added", e);
            }
        }

        buildQuickRow();
        buildActionRow();
        buildPinnedRow();
    }

    public void setSuggest(Suggest suggest) {
        if (suggest != null) {
            mDict = suggest.getDictionary();
        }
    }

    /** Перечитать имена и буфер при открытии клавиатуры. */
    public void refresh() {
        buildPinnedRow();
    }

    public void destroy() {
        if (mClipboard != null) {
            try {
                mClipboard.removePrimaryClipChangedListener(mClipListener);
            } catch (Exception ignored) {
            }
        }
    }

    private int dp(int value) {
        return (int) (value * mDensity + 0.5f);
    }

    private TextView makeChip(String label, boolean accent, final Runnable onClick) {
        TextView tv = new TextView(mService);
        tv.setText(label);
        tv.setTextSize(14f);
        tv.setTextColor(accent ? Color.parseColor("#FF33B5E5") : Color.parseColor("#FFFFFFFF"));
        tv.setBackgroundResource(accent
                ? R.drawable.bg_panel_chip_accent
                : R.drawable.bg_panel_chip);
        int px = dp(10);
        int py = dp(5);
        tv.setPadding(px, py, px, py);
        tv.setSingleLine(true);
        tv.setFocusable(false);
        tv.setClickable(true);
        tv.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    onClick.run();
                } catch (Throwable t) {
                    Log.e(TAG, "AiPanel: chip click failed", t);
                    Toast.makeText(mService.getApplicationContext(),
                            "Ошибка панели AI CHAT", Toast.LENGTH_SHORT).show();
                }
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(3), 0, dp(3), 0);
        tv.setLayoutParams(lp);
        return tv;
    }

    private void insertText(String text) {
        mService.insertPanelText(text);
    }

    private void buildQuickRow() {
        if (mQuickRow == null) return;
        mQuickRow.removeAllViews();
        for (final String text : QUICK_INSERTS) {
            mQuickRow.addView(makeChip(text, false, new Runnable() {
                @Override
                public void run() {
                    insertText(text);
                }
            }));
        }
    }

    private void buildActionRow() {
        if (mActionRow == null) return;
        mActionRow.removeAllViews();
        for (final String text : ACTION_TEMPLATES) {
            mActionRow.addView(makeChip(text, false, new Runnable() {
                @Override
                public void run() {
                    insertText(text + " ");
                }
            }));
        }
    }

    private void buildPinnedRow() {
        if (mPinnedRow == null || mDict == null) return;
        mPinnedRow.removeAllViews();
        mPinnedRow.addView(clipboardChip());
        for (final String name : mDict.getNames()) {
            mPinnedRow.addView(makeChip(name, false, new Runnable() {
                @Override
                public void run() {
                    insertText(name + " ");
                }
            }));
        }
        for (final String text : mDict.getPinned()) {
            TextView chip = makeChip(text, false, new Runnable() {
                @Override
                public void run() {
                    insertText(text);
                }
            });
            chip.setOnLongClickListener(new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View v) {
                    showEditPinnedDialog(text);
                    return true;
                }
            });
            mPinnedRow.addView(chip);
        }
        mPinnedRow.addView(makeChip("+ добавить", true, new Runnable() {
            @Override
            public void run() {
                showAddPinnedDialog();
            }
        }));
    }

    // ---------- Буфер обмена ----------

    private static class ClipInfo {
        final String text;
        final boolean isImage;

        ClipInfo(String text, boolean isImage) {
            this.text = text;
            this.isImage = isImage;
        }
    }

    private ClipInfo readClip() {
        try {
            if (mClipboard == null || !mClipboard.hasPrimaryClip()) return null;
            ClipData clip = mClipboard.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) return null;
            ClipData.Item item = clip.getItemAt(0);
            if (item == null) return null;
            if (item.getText() != null || item.getHtmlText() != null) {
                CharSequence raw = item.getText() != null
                        ? item.getText()
                        : item.coerceToText(mService);
                if (raw != null && raw.toString().trim().length() > 0) {
                    return new ClipInfo(raw.toString(), false);
                }
            }
            String intentType = item.getIntent() != null && item.getIntent().getType() != null
                    ? item.getIntent().getType() : "";
            boolean isImage = item.getUri() != null
                    || intentType.startsWith("image/")
                    || (clip.getDescription() != null
                            && clip.getDescription().hasMimeType("image/*"));
            if (isImage) return new ClipInfo(null, true);
            return null;
        } catch (Exception e) {
            Log.w(TAG, "AiPanel: readClip failed", e);
            return null;
        }
    }

    /** Безопасное превью: печатные символы, без переносов строк, до 24 символов. */
    private String previewText(String text) {
        if (text == null) return null;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n' || c == '\r' || c == '\t') {
                sb.append(' ');
            } else if (Character.isISOControl(c) || !Character.isDefined(c) || c == '\uFFFD') {
                // пропускаем
            } else {
                sb.append(c);
            }
        }
        String clean = sb.toString().replaceAll("\\s+", " ").trim();
        if (clean.isEmpty()) return null;
        return clean.length() > 24 ? clean.substring(0, 24) + "…" : clean;
    }

    private void syncClipboard() {
        try {
            if (mDict == null) return;
            ClipInfo info = readClip();
            if (info != null && info.text != null) {
                mDict.addClipHistory(info.text);
            }
            buildPinnedRow();
        } catch (Exception e) {
            Log.w(TAG, "AiPanel: syncClipboard failed", e);
        }
    }

    private TextView clipboardChip() {
        ClipInfo info = readClip();
        String historyFirst = null;
        java.util.List<String> history = mDict.getClipHistory();
        if (!history.isEmpty()) historyFirst = history.get(0);
        String preview;
        if (info != null && info.text != null) {
            preview = previewText(info.text);
        } else if (info != null && info.isImage) {
            preview = null;
        } else {
            preview = previewText(historyFirst);
        }
        String label = preview != null ? "📋 " + preview : "📋 Вставить";
        final TextView chip = makeChip(label, true, new Runnable() {
            @Override
            public void run() {
                ClipInfo cur = readClip();
                if (cur != null && cur.text != null) {
                    insertText(cur.text);
                } else if (!mDict.getClipHistory().isEmpty()) {
                    showClipHistoryDialog();
                } else if (cur != null && cur.isImage) {
                    Toast.makeText(mService.getApplicationContext(),
                            "В буфере обмена картинка — как текст её вставить нельзя",
                            Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(mService.getApplicationContext(),
                            "Буфер обмена пуст", Toast.LENGTH_SHORT).show();
                }
            }
        });
        chip.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                try {
                    ClipInfo cur = readClip();
                    if (cur != null && cur.text != null) {
                        mDict.addClipHistory(cur.text);
                    }
                    showClipHistoryDialog();
                } catch (Throwable t) {
                    Log.e(TAG, "AiPanel: clip history long click failed", t);
                }
                return true;
            }
        });
        return chip;
    }

    private void showClipHistoryDialog() {
        try {
            final java.util.List<String> history = mDict.getClipHistory();
            if (history.isEmpty()) {
                ClipInfo cur = readClip();
                String msg = (cur != null && cur.isImage)
                        ? "В буфере обмена картинка — как текст её вставить нельзя"
                        : "Буфер обмена пуст";
                Toast.makeText(mService.getApplicationContext(), msg, Toast.LENGTH_SHORT).show();
                return;
            }
            CharSequence[] labels = new CharSequence[history.size()];
            for (int i = 0; i < history.size(); i++) {
                String preview = previewText(history.get(i));
                labels[i] = preview != null ? "📋 " + preview : "📋 Вставить";
            }
            AlertDialog dialog = new AlertDialog.Builder(mService,
                    android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("Буфер обмена (последние " + history.size() + ")")
                    .setItems(labels, new android.content.DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(android.content.DialogInterface d, int which) {
                            try {
                                insertText(history.get(which));
                            } catch (Throwable t) {
                                Log.e(TAG, "AiPanel: clip history pick failed", t);
                            }
                        }
                    })
                    .setNegativeButton("Закрыть", null)
                    .create();
            showDialogSafely(dialog);
        } catch (Throwable t) {
            Log.e(TAG, "AiPanel: showClipHistoryDialog failed", t);
            toastDialogError();
        }
    }

    // ---------- Закреплённые плашки ----------

    private void showAddPinnedDialog() {
        Log.i(TAG, "AiPanel: open add pinned dialog");
        try {
            final EditText input = makeDialogInput("Фраза или символ", "");
            final AlertDialog dialog = new AlertDialog.Builder(mService,
                    android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("Закрепить плашку")
                    .setView(wrapDialogView(input))
                    .setPositiveButton("Закрепить", null)
                    .setNegativeButton("Отмена", null)
                    .create();
            dialog.setOnShowListener(new android.content.DialogInterface.OnShowListener() {
                @Override
                public void onShow(android.content.DialogInterface d) {
                    try {
                        input.requestFocus();
                        android.widget.Button button =
                                dialog.getButton(AlertDialog.BUTTON_POSITIVE);
                        if (button == null) return;
                        button.setOnClickListener(new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                try {
                                    String text = input.getText().toString().trim();
                                    if (text.isEmpty()) {
                                        input.setError("Введите текст");
                                    } else {
                                        mDict.addPinned(text);
                                        buildPinnedRow();
                                        dialog.dismiss();
                                    }
                                } catch (Throwable t) {
                                    Log.e(TAG, "AiPanel: add pinned failed", t);
                                    toastDialogError();
                                }
                            }
                        });
                    } catch (Throwable t) {
                        Log.e(TAG, "AiPanel: add pinned dialog setup failed", t);
                    }
                }
            });
            showDialogSafely(dialog);
        } catch (Throwable t) {
            Log.e(TAG, "AiPanel: showAddPinnedDialog failed", t);
            toastDialogError();
        }
    }

    private void showEditPinnedDialog(final String oldText) {
        try {
            final EditText input = makeDialogInput("Фраза или символ", oldText);
            final AlertDialog dialog = new AlertDialog.Builder(mService,
                    android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("Изменить плашку")
                    .setView(wrapDialogView(input))
                    .setPositiveButton("Сохранить", null)
                    .setNeutralButton("Убрать", null)
                    .setNegativeButton("Отмена", null)
                    .create();
            dialog.setOnShowListener(new android.content.DialogInterface.OnShowListener() {
                @Override
                public void onShow(android.content.DialogInterface d) {
                    try {
                        input.requestFocus();
                        input.setSelection(input.getText().length());
                        android.widget.Button positive =
                                dialog.getButton(AlertDialog.BUTTON_POSITIVE);
                        if (positive != null) {
                            positive.setOnClickListener(new View.OnClickListener() {
                                @Override
                                public void onClick(View v) {
                                    try {
                                        String text = input.getText().toString().trim();
                                        if (text.isEmpty()) {
                                            input.setError("Введите текст");
                                        } else {
                                            mDict.updatePinned(oldText, text);
                                            buildPinnedRow();
                                            dialog.dismiss();
                                        }
                                    } catch (Throwable t) {
                                        Log.e(TAG, "AiPanel: edit pinned failed", t);
                                        toastDialogError();
                                    }
                                }
                            });
                        }
                        android.widget.Button neutral =
                                dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
                        if (neutral != null) {
                            neutral.setOnClickListener(new View.OnClickListener() {
                                @Override
                                public void onClick(View v) {
                                    try {
                                        mDict.removePinned(oldText);
                                        buildPinnedRow();
                                        dialog.dismiss();
                                    } catch (Throwable t) {
                                        Log.e(TAG, "AiPanel: remove pinned failed", t);
                                        toastDialogError();
                                    }
                                }
                            });
                        }
                    } catch (Throwable t) {
                        Log.e(TAG, "AiPanel: edit pinned dialog setup failed", t);
                    }
                }
            });
            showDialogSafely(dialog);
        } catch (Throwable t) {
            Log.e(TAG, "AiPanel: showEditPinnedDialog failed", t);
            toastDialogError();
        }
    }

    private EditText makeDialogInput(String hintText, String initial) {
        EditText input = new EditText(mService);
        input.setHint(hintText);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setSingleLine(true);
        input.setTextColor(Color.parseColor("#FFFFFFFF"));
        input.setHintTextColor(Color.parseColor("#FF9E9E9E"));
        input.setText(initial);
        return input;
    }

    private View wrapDialogView(View view) {
        FrameLayout frame = new FrameLayout(mService);
        frame.setPadding(dp(20), dp(8), dp(20), 0);
        frame.addView(view, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return frame;
    }

    private void toastDialogError() {
        Toast.makeText(mService.getApplicationContext(),
                "Не удалось открыть окно", Toast.LENGTH_SHORT).show();
    }

    /**
     * Диалог из IME должен быть привязан к окну клавиатуры: тот же токен,
     * что и у окна ввода, иначе Android выдаёт BadTokenException и приложение падает.
     */
    private boolean showDialogSafely(AlertDialog dialog) {
        try {
            Window window = dialog.getWindow();
            if (window != null) {
                WindowManager.LayoutParams lp = window.getAttributes();
                IBinder token = mRootView != null ? mRootView.getWindowToken() : null;
                if (token == null) {
                    try {
                        android.app.Dialog imeDialog = mService.getWindow();
                        if (imeDialog != null && imeDialog.getWindow() != null) {
                            token = imeDialog.getWindow().getDecorView().getWindowToken();
                        }
                    } catch (Exception e) {
                        Log.w(TAG, "AiPanel: no IME window token", e);
                    }
                }
                if (token != null) {
                    lp.token = token;
                    lp.type = WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG;
                }
                window.setAttributes(lp);
                window.addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
                window.setSoftInputMode(
                        WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
            }
            dialog.show();
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "AiPanel: dialog show failed", t);
            try {
                dialog.dismiss();
            } catch (Exception ignored) {
            }
            toastDialogError();
            return false;
        }
    }
}
