/*
 * Predictive input adapter for Hacker's Keyboard.
 * Uses the built-in binary frequency dictionary (assets/dict_ru.bin, assets/dict_en.bin)
 * with prefix search, user-learned words, character names and context n-grams.
 */

package org.pocketworkstation.pckeyboard;

import android.content.Context;
import android.content.SharedPreferences;
import android.preference.PreferenceManager;
import android.view.View;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public class Suggest {
    private static final String TAG = "PCKeyboard";

    public static final int APPROX_MAX_WORD_LENGTH = 32;

    public static final int CORRECTION_NONE = 0;
    public static final int CORRECTION_BASIC = 1;
    public static final int CORRECTION_FULL = 2;
    public static final int CORRECTION_FULL_BIGRAM = 3;

    public static final int DIC_USER_TYPED = 0;
    public static final int DIC_MAIN = 1;
    public static final int DIC_USER = 2;
    public static final int DIC_AUTO = 3;
    public static final int DIC_CONTACTS = 4;
    public static final int DIC_TYPE_LAST_ID = 4;

    static final int LARGE_DICTIONARY_THRESHOLD = 200 * 1000;

    private static final int MAX_SUGGESTIONS = 5;

    private final PredictiveDictionary mDictionary;

    private Dictionary mUserDictionary;
    private Dictionary mAutoDictionary;
    private Dictionary mContactsDictionary;
    private Dictionary mUserBigramDictionary;

    private int mPrefMaxSuggestions = MAX_SUGGESTIONS;
    private int mCorrectionMode = CORRECTION_BASIC;
    private boolean mAutoTextEnabled;

    private final int[] mNextLettersFrequencies = new int[1280];
    private final ArrayList<CharSequence> mSuggestions = new ArrayList<CharSequence>();
    private boolean mHaveCorrection;

    private String mLanguage = "en";
    private String mPrevWord;
    private String mPrev2Word;
    private String mLastTyped = "";

    public Suggest(Context context, int[] dictionaryResId) {
        Context app = context.getApplicationContext();
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        mDictionary = new PredictiveDictionary(prefs, app);
        Thread warmup = new Thread(new Runnable() {
            @Override
            public void run() {
                mDictionary.prewarm();
            }
        }, "dict-prewarm");
        warmup.setDaemon(true);
        warmup.start();
    }

    public PredictiveDictionary getDictionary() {
        return mDictionary;
    }

    /** Частые слова, имена и выученные слова для строки подсказок без ввода. */
    public List<CharSequence> getIdleSuggestions(int limit) {
        List<CharSequence> out = new ArrayList<CharSequence>();
        for (String word : mDictionary.frequentWords(mLanguage, limit)) {
            out.add(word);
        }
        return out;
    }

    public void setLanguage(String locale) {
        if (locale == null) {
            mLanguage = "en";
            return;
        }
        String lower = locale.toLowerCase(Locale.ROOT);
        if (lower.startsWith("ru")) {
            mLanguage = "ru";
        } else {
            mLanguage = "en";
        }
    }

    public void setAutoTextEnabled(boolean enabled) {
        mAutoTextEnabled = enabled;
    }

    public int getCorrectionMode() {
        return mCorrectionMode;
    }

    public void setCorrectionMode(int mode) {
        mCorrectionMode = mode;
    }

    public boolean hasMainDictionary() {
        return true;
    }

    public int getApproxMaxWordLength() {
        return APPROX_MAX_WORD_LENGTH;
    }

    public void setUserDictionary(Dictionary userDictionary) {
        mUserDictionary = userDictionary;
    }

    public void setContactsDictionary(Dictionary contactsDictionary) {
        mContactsDictionary = contactsDictionary;
    }

    public void setAutoDictionary(Dictionary autoDictionary) {
        mAutoDictionary = autoDictionary;
    }

    public void setUserBigramDictionary(Dictionary userBigramDictionary) {
        mUserBigramDictionary = userBigramDictionary;
    }

    public void setMaxSuggestions(int maxSuggestions) {
        if (maxSuggestions < 1 || maxSuggestions > 100) {
            throw new IllegalArgumentException("maxSuggestions must be between 1 and 100");
        }
        mPrefMaxSuggestions = maxSuggestions;
    }

    public List<CharSequence> getSuggestions(View view, WordComposer wordComposer,
            boolean includeTypedWordIfValid, CharSequence prevWordForBigram) {
        mHaveCorrection = false;
        mSuggestions.clear();
        Arrays.fill(mNextLettersFrequencies, 0);

        if (wordComposer == null || wordComposer.size() == 0) {
            return mSuggestions;
        }
        CharSequence typedSeq = wordComposer.getTypedWord();
        if (typedSeq == null || typedSeq.length() == 0) {
            return mSuggestions;
        }
        String typed = typedSeq.toString();
        mLastTyped = typed.toLowerCase(Locale.ROOT);

        String prev = prevWordForBigram == null ? null : prevWordForBigram.toString().trim();
        if (prev != null && prev.length() > 0) {
            if (mPrevWord != null && !mPrevWord.equalsIgnoreCase(prev)) {
                mPrev2Word = mPrevWord;
            }
            mPrevWord = prev;
        } else {
            mPrevWord = null;
            mPrev2Word = null;
        }

        mSuggestions.add(typed);

        int limit = Math.max(1, mPrefMaxSuggestions - 1);
        List<String> candidates = mDictionary.suggest(typed, mPrevWord, mPrev2Word, mLanguage, limit, false);

        // Автокоррекция: только если по префиксу ничего не найдено и слово не похоже на имя/выученное.
        String correction = null;
        if (mCorrectionMode != CORRECTION_NONE && typed.length() >= 3 && candidates.isEmpty()) {
            correction = mDictionary.correct(typed, mLanguage);
        }
        if (correction != null && !correction.equalsIgnoreCase(typed)) {
            mSuggestions.add(correction);
        }

        for (String cand : candidates) {
            if (mSuggestions.size() >= mPrefMaxSuggestions + 1) break;
            boolean dup = false;
            for (CharSequence existing : mSuggestions) {
                if (existing.toString().equalsIgnoreCase(cand)) {
                    dup = true;
                    break;
                }
            }
            if (!dup) {
                mSuggestions.add(cand);
            }
        }

        // Следующие буквы для подсветки/приоритета пробела.
        int prefixLen = typed.length();
        for (int i = 1; i < mSuggestions.size(); i++) {
            CharSequence s = mSuggestions.get(i);
            if (s.length() > prefixLen) {
                char c = Character.toLowerCase(s.charAt(prefixLen));
                if (c < mNextLettersFrequencies.length) {
                    mNextLettersFrequencies[c] += 100;
                }
            }
        }

        if (mCorrectionMode == CORRECTION_FULL || mCorrectionMode == CORRECTION_FULL_BIGRAM) {
            if (!isValidWord(typed) && mSuggestions.size() > 1) {
                mHaveCorrection = true;
            }
        }
        return mSuggestions;
    }

    /** Запоминает выбранное/введённое слово и его контекст. */
    public void learnSelected(String word) {
        if (word == null) return;
        String clean = word.trim();
        if (clean.length() < 2) return;
        mDictionary.learn(clean);
        if (mPrevWord != null && !mPrevWord.equalsIgnoreCase(clean)) {
            mDictionary.learnBigram(mPrevWord, clean);
            if (mPrev2Word != null) {
                mDictionary.learnTrigram(mPrev2Word, mPrevWord, clean);
            }
            mPrev2Word = mPrevWord;
            mPrevWord = clean;
        }
    }

    public int[] getNextLettersFrequencies() {
        return mNextLettersFrequencies;
    }

    public boolean hasMinimalCorrection() {
        return mHaveCorrection;
    }

    public boolean isValidWord(final CharSequence word) {
        if (word == null || word.length() == 0) return false;
        if (mDictionary.isValidWord(word.toString(), mLanguage)) return true;
        if (mUserDictionary != null && mUserDictionary.isValidWord(word)) return true;
        if (mAutoDictionary != null && mAutoDictionary.isValidWord(word)) return true;
        if (mContactsDictionary != null && mContactsDictionary.isValidWord(word)) return true;
        return false;
    }

    public void close() {
        mDictionary.close();
    }
}
