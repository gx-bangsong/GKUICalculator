/*
 * SPDX-FileCopyrightText: 2016 The Android Open Source Project
 * SPDX-License-Identifier: Apache-2.0
 */

// TODO: Copy & more general paste in formula?  Note that this requires
//       great care: Currently the text version of a displayed formula
//       is not directly useful for re-evaluating the formula later, since
//       it contains ellipses representing subexpressions evaluated with
//       a different degree mode.  Rather than supporting copy from the
//       formula window, we may eventually want to support generation of a
//       more useful text version in a separate window.  It's not clear
//       this is worth the added (code and user) complexity.

package com.android.calculator2;

import static com.android.calculator2.CalculatorFormula.OnFormulaContextMenuClickListener;

import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.content.ClipData;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.res.Resources;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Looper;
import android.text.Editable;
import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spannable;
import android.text.Selection;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.util.Log;
import android.util.TypedValue;
import android.view.ActionMode;
import android.view.Gravity;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.View.OnLongClickListener;
import android.view.ViewTreeObserver;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AppCompatActivity;
import androidx.constraintlayout.motion.widget.MotionLayout;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;

import com.android.calculator2.CalculatorFormula.OnTextSizeChangeListener;
import com.android.calculator2.tools.ToolHost;
import com.android.calculator2.tools.ToolId;
import com.android.calculator2.tools.ToolManager;
import com.android.calculator2.tools.ToolMode;
import com.android.calculator2.tools.data.ExchangeRateRepository;
import com.android.calculator2.tools.modes.BmiMode;
import com.android.calculator2.tools.modes.CalculatorMode;
import com.android.calculator2.tools.modes.CurrencyConverterMode;
import com.android.calculator2.tools.modes.DateMode;
import com.android.calculator2.tools.modes.MortgageMode;
import com.android.calculator2.tools.modes.ProgrammerMode;
import com.android.calculator2.tools.modes.RelationshipMode;
import com.android.calculator2.tools.modes.TaxMode;
import com.android.calculator2.tools.modes.UnitConverterMode;
import com.android.calculator2.tools.model.RelationshipCalculator;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInput;
import java.io.ObjectInputStream;
import java.io.ObjectOutput;
import java.io.ObjectOutputStream;
import java.math.BigDecimal;
import java.text.DecimalFormatSymbols;
import java.util.Map;

public class Calculator extends AppCompatActivity
        implements OnTextSizeChangeListener, AlertDialogFragment.OnClickListener,
        Evaluator.EvaluationListener, /* for main result */
        OnLongClickListener,
        ToolHost {

    private static final String TAG = "Calculator";
    /**
     * Constant for an invalid resource id.
     */
    public static final int INVALID_RES_ID = -1;

    private enum CalculatorState {
        INPUT,          // Result and formula both visible, no evaluation requested,
                        // Though result may be visible on bottom line.
        EVALUATE,       // Both visible, evaluation requested, evaluation/animation incomplete.
                        // Not used for instant result evaluation.
        INIT,           // Very temporary state used as alternative to EVALUATE
                        // during reinitialization.  Do not animate on completion.
        INIT_FOR_RESULT,  // Identical to INIT, but evaluation is known to terminate
                          // with result, and current expression has been copied to history.
        RESULT,         // Result displayed, formula invisible.
                        // If we are in RESULT state, the formula was evaluated without
                        // error to initial precision.
                        // The current formula is now also the last history entry.
        ERROR           // Error displayed: Formula visible, result shows error message.
                        // Display similar to INPUT state.
    }
    // Normal transition sequence is
    // INPUT -> EVALUATE -> RESULT (or ERROR) -> INPUT
    // A RESULT -> ERROR transition is possible in rare corner cases, in which
    // a higher precision evaluation exposes an error.  This is possible, since we
    // initially evaluate assuming we were given a well-defined problem.  If we
    // were actually asked to compute sqrt(<extremely tiny negative number>) we produce 0
    // unless we are asked for enough precision that we can distinguish the argument from zero.
    // ERROR and RESULT are translated to INIT or INIT_FOR_RESULT state if the application
    // is restarted in that state.  This leads us to recompute and redisplay the result
    // ASAP.
    // In INIT_FOR_RESULT, and RESULT state, a copy of the current
    // expression has been saved in the history db; in the other states, it has not.
    // TODO: Possibly save a bit more information, e.g. its initial display string
    // or most significant digit position, to speed up restart.

    private static final String NAME = "Calculator";
    private static final String KEY_DISPLAY_STATE = NAME + "_display_state";
    private static final String KEY_UNPROCESSED_CHARS = NAME + "_unprocessed_chars";
    /**
     * Associated value is a byte array holding the evaluator state.
     */
    private static final String KEY_EVAL_STATE = NAME + "_eval_state";
    private static final String KEY_INVERSE_MODE = NAME + "_inverse_mode";

    private final ViewTreeObserver.OnPreDrawListener mPreDrawListener =
            new ViewTreeObserver.OnPreDrawListener() {
        @Override
        public boolean onPreDraw() {
            int caret = mFormulaText.getSelectionStart();
            if (!toolOwnsDisplay() && caret >= 0 && caret < mFormulaText.length()
                    && mFormulaText.getLayout() != null) {
                int x = (int) mFormulaText.getLayout().getPrimaryHorizontal(caret)
                        + mFormulaText.getCompoundPaddingLeft();
                mFormulaContainer.scrollTo(Math.max(0, x - mFormulaContainer.getWidth() / 2), 0);
            } else {
                mFormulaContainer.scrollTo(mFormulaText.getRight(), 0);
            }
            final ViewTreeObserver observer = mFormulaContainer.getViewTreeObserver();
            if (observer.isAlive()) {
                observer.removeOnPreDrawListener(this);
            }
            return false;
        }
    };

    private final Evaluator.Callback mEvaluatorCallback = new Evaluator.Callback() {
        @Override
        public void onMemoryStateChanged() {
            mFormulaText.onMemoryStateChanged();
        }

        @Override
        public void showMessageDialog(@StringRes int title, @StringRes int message,
                @StringRes int positiveButtonLabel, String tag) {
            AlertDialogFragment.showMessageDialog(Calculator.this, title, message,
                    positiveButtonLabel, tag);

        }
    };

    private final OnDisplayMemoryOperationsListener mOnDisplayMemoryOperationsListener =
            new OnDisplayMemoryOperationsListener() {
        @Override
        public boolean shouldDisplayMemory() {
            return mEvaluator.getMemoryIndex() != 0;
        }
    };

    private final OnFormulaContextMenuClickListener mOnFormulaContextMenuClickListener =
            new OnFormulaContextMenuClickListener() {
        @Override
        public boolean onPaste(ClipData clip) {
            if(toolOwnsDisplay())return false;
            final ClipData.Item item = clip.getItemCount() == 0 ? null : clip.getItemAt(0);
            if (item == null) {
                // nothing to paste, bail early...
                return false;
            }

            // Check if the item is a previously copied result, otherwise paste as raw text.
            final Uri uri = item.getUri();
            if (uri != null && mEvaluator.isLastSaved(uri)) {
                clearIfNotInputState();
                mEvaluator.appendExpr(mEvaluator.getSavedIndex());
                redisplayAfterFormulaChange();
            } else {
                addChars(item.coerceToText(Calculator.this).toString(), false);
            }
            return true;
        }

        @Override
        public void onMemoryRecall() {
            if(toolOwnsDisplay())return;
            clearIfNotInputState();
            long memoryIndex = mEvaluator.getMemoryIndex();
            if (memoryIndex != 0) {
                mEvaluator.appendExpr(mEvaluator.getMemoryIndex());
                redisplayAfterFormulaChange();
            }
        }
    };


    private final TextWatcher mFormulaTextWatcher = new TextWatcher() {
        @Override
        public void beforeTextChanged(CharSequence charSequence, int start, int count, int after) {
        }

        @Override
        public void onTextChanged(CharSequence charSequence, int start, int count, int after) {
        }

        @Override
        public void afterTextChanged(Editable editable) {
            final ViewTreeObserver observer = mFormulaContainer.getViewTreeObserver();
            if (observer.isAlive()) {
                observer.removeOnPreDrawListener(mPreDrawListener);
                observer.addOnPreDrawListener(mPreDrawListener);
            }
        }
    };

    private CalculatorState mCurrentState;
    private Evaluator mEvaluator;

    private TextView mModeView;
    private CalculatorFormula mFormulaText;
    private HapticButton mDeleteButton;
    private CalculatorResult mResultText;
    // Formula selection before ACTION_DOWN dismisses any selection toolbar.
    private int mPadFormulaStart = -1;
    private int mPadFormulaEnd = -1;

    private HorizontalScrollView mFormulaContainer;
    private DisplayMotionLayout mMainCalculator;

    private ToolManager mToolManager;
    private ViewGroup mToolControlSlot;

    // Scientific-pad toggle (collapsed by default so the display / numeric pad get more room;
    // the layout grows the display automatically when the scientific pad is hidden).
    private static final String PREFS_NAME = "calc_tools";
    private static final String PREF_SCIENTIFIC = "scientific_pad_visible";
    private static final String PREF_SHOW_FRACTION = "show_exact_fraction";
    private static final String PREF_PERCENT_OF_VALUE = "percent_of_value";

    /** Most lines a Chinese-uppercase result may wrap onto before it starts shrinking. */
    private static final int UPPERCASE_MAX_LINES = 4;
    /** Fallback tool result size (sp) if no tool has asked for one. */
    private static final float DEFAULT_TOOL_RESULT_SP = 14f;
    /** 123 / fx / units / currency segmented control hosted by the tool bar. */
    private com.android.calculator2.tools.ui.ToolBarView mModeBar;
    private View mSegmentBasicView;
    private View mSegmentScientificView;
    private View mSegmentUnitView;
    private View mSegmentCurrencyView;
    private boolean mScientificVisible;
    private float mResultTextSizeOriginalPx;
    // Original paddings of the formula/result views (saved in onCreate, restored on leaving tool mode).
    private int mFormulaPadTop, mFormulaPadBottom;
    private int mResultPadTop, mResultPadBottom;

    private TextView mInverseToggle;
    private TextView mModeToggle;

    // Chinese-uppercase-numerals (中文大写数字) toggle. It takes the place of the DEG/RAD
    // indicator in the tools that show amounts, where the angle mode means nothing.
    private TextView mUppercaseToggle;
    private boolean mUppercaseNumbers;
    /** Whether the 大写 toggle is the one that hid the DEG/RAD indicator. */
    private boolean mModeViewHidden;
    /** Result text size (sp) the active tool asked for; the 大写 output shrinks from there. */
    private float mToolResultSp;
    /** Last text handed to {@link #setToolResult}, used by the fitter below. */
    private CharSequence mLastToolResult;
    private final Runnable mFitUppercaseResult = this::fitUppercaseResult;

    private View[] mInvertibleButtons;
    private View[] mInverseButtons;

    // Characters that were recently entered at the end of the display that have not yet
    // been added to the underlying expression.
    private String mUnprocessedChars = null;

    // Color to highlight unprocessed characters from physical keyboard.
    // TODO: should probably match this to the error color?
    private ForegroundColorSpan mUnprocessedColorSpan = new ForegroundColorSpan(Color.RED);

    // Whether the display is one line.
    private boolean mIsOneLine;
    private FractionResult mFractionResult;

    /**
     * Map the old saved state to a new state reflecting requested result reevaluation.
     */
    private CalculatorState mapFromSaved(CalculatorState savedState) {
        switch (savedState) {
            case RESULT:
            case INIT_FOR_RESULT:
                // Evaluation is expected to terminate normally.
                return CalculatorState.INIT_FOR_RESULT;
            case ERROR:
            case INIT:
                return CalculatorState.INIT;
            case EVALUATE:
            case INPUT:
                return savedState;
            default:
                throw new AssertionError("Impossible saved state");
        }
    }

    /**
     * Restore Evaluator state and mCurrentState from savedInstanceState.
     * Return true if the toolbar should be visible.
     */
    private void restoreInstanceState(Bundle savedInstanceState) {
        final CalculatorState savedState = CalculatorState.values()[
                savedInstanceState.getInt(KEY_DISPLAY_STATE,
                        CalculatorState.INPUT.ordinal())];
        setState(savedState);
        CharSequence unprocessed = savedInstanceState.getCharSequence(KEY_UNPROCESSED_CHARS);
        if (unprocessed != null) {
            mUnprocessedChars = unprocessed.toString();
        }
        byte[] state = savedInstanceState.getByteArray(KEY_EVAL_STATE);
        if (state != null) {
            try (ObjectInput in = new ObjectInputStream(new ByteArrayInputStream(state))) {
                mEvaluator.restoreInstanceState(in);
            } catch (Throwable ignored) {
                // When in doubt, revert to clean state
                mCurrentState = CalculatorState.INPUT;
                mEvaluator.clearMain();
            }
        }
        onInverseToggled(savedInstanceState.getBoolean(KEY_INVERSE_MODE));
        // TODO: We're currently not saving and restoring scroll position.
        //       We probably should.  Details may require care to deal with:
        //         - new display size
        //         - slow recomputation if we've scrolled far.
    }

    private void restoreDisplay() {
        onModeChanged(mEvaluator.getDegreeMode(Evaluator.MAIN_INDEX));
        if (mCurrentState != CalculatorState.RESULT
            && mCurrentState != CalculatorState.INIT_FOR_RESULT) {
            redisplayFormula();
        }
        if (mCurrentState == CalculatorState.INPUT) {
            // This resultText will explicitly call evaluateAndNotify when ready.
            mResultText.setShouldEvaluateResult(CalculatorResult.SHOULD_EVALUATE, this);
        } else {
            // Just reevaluate.
            setState(mapFromSaved(mCurrentState));
            // Request evaluation when we know display width.
            mResultText.setShouldEvaluateResult(CalculatorResult.SHOULD_REQUIRE, this);
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        setContentView(R.layout.activity_calculator);
        setupEdgeToEdge();
        setSupportActionBar(findViewById(R.id.toolbar));

        // Hide all default options in the ActionBar.
        getSupportActionBar().setDisplayOptions(0);

        mMainCalculator = findViewById(R.id.main_calculator);
        final androidx.appcompat.widget.Toolbar topToolbar = findViewById(R.id.toolbar);
        topToolbar.setNavigationIcon(R.drawable.ic_history);
        topToolbar.setNavigationContentDescription(R.string.menu_history);
        topToolbar.setNavigationOnClickListener(v -> requestHistory());

        mModeView = findViewById(R.id.mode);
        mFormulaText = findViewById(R.id.formula);
        mDeleteButton = findViewById(R.id.del);
        mResultText = findViewById(R.id.result);
        mResultTextSizeOriginalPx = mResultText.getTextSize();
        mFractionResult=new FractionResult(this,mResultText);
        mResultText.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob) -> {
            if(mCurrentState==CalculatorState.RESULT&&!toolOwnsDisplay())positionCompletedResult();
        });
        mFormulaPadTop = mFormulaText.getPaddingTop();
        mFormulaPadBottom = mFormulaText.getPaddingBottom();
        mResultPadTop = mResultText.getPaddingTop();
        mResultPadBottom = mResultText.getPaddingBottom();
        mFormulaContainer = findViewById(R.id.formula_scroll_view);
        mToolControlSlot = findViewById(R.id.tool_control_slot);
        setupScientificToggle();
        mEvaluator = Evaluator.getInstance(this);
        mEvaluator.setCallback(mEvaluatorCallback);
        mResultText.setEvaluator(mEvaluator, Evaluator.MAIN_INDEX);
        KeyMaps.setActivity(this);

        final TextView dpButton = findViewById(R.id.input_pad).findViewById(R.id.dec_point);
        dpButton.setText(getDecimalSeparator());

        mInverseToggle = findViewById(R.id.toggle_inv);
        mModeToggle = findViewById(R.id.toggle_mode);
        setupUppercaseToggle();

        mIsOneLine = mResultText.getVisibility() == View.INVISIBLE;

        mInvertibleButtons = new View[] {
                findViewById(R.id.fun_sin),
                findViewById(R.id.fun_cos),
                findViewById(R.id.fun_tan),
                findViewById(R.id.fun_ln),
                findViewById(R.id.fun_log),
                findViewById(R.id.op_sqrt)
        };
        mInverseButtons = new View[] {
                findViewById(R.id.fun_arcsin),
                findViewById(R.id.fun_arccos),
                findViewById(R.id.fun_arctan),
                findViewById(R.id.fun_exp),
                findViewById(R.id.fun_10pow),
                findViewById(R.id.op_sqr)
        };

        mMainCalculator.setTransitionListener(new MotionLayout.TransitionListener() {
            @Override
            public void onTransitionStarted(MotionLayout motionLayout, int startId, int endId) {
                if (startId == R.id.start_state) {
                    showHistoryFragment();
                }
            }

            @Override
            public void onTransitionChange(MotionLayout motionLayout, int startId, int endId,
                                           float progress) {
                if(mHistoryPane!=null)mHistoryPane.invalidateSystemBarBackground();
            }

            @Override
            public void onTransitionCompleted(MotionLayout motionLayout, int currentId) {
                if (currentId == R.id.start_state) {
                    removeHistoryFragment();
                }
                if(mHistoryPane!=null)mHistoryPane.invalidateSystemBarBackground();
            }

            @Override
            public void onTransitionTrigger(MotionLayout motionLayout, int triggerId,
                                            boolean positive, float progress) {
            }
        });

        mFormulaText.setOnContextMenuClickListener(mOnFormulaContextMenuClickListener);
        mFormulaText.setOnDisplayMemoryOperationsListener(mOnDisplayMemoryOperationsListener);

        mFormulaText.setOnTextSizeChangeListener(this);
        mFormulaText.addTextChangedListener(mFormulaTextWatcher);
        mDeleteButton.setOnLongClickListener(this);

        // Life-calculation tool bar: the mode pill is the only tool switcher.
        mToolManager = new ToolManager(this, this, findViewById(R.id.tool_bar));
        mToolManager.register(new CalculatorMode());
        mToolManager.register(new UnitConverterMode());
        mToolManager.register(new CurrencyConverterMode());
        mToolManager.register(new MortgageMode());
        mToolManager.register(new TaxMode());
        mToolManager.register(new BmiMode());
        mToolManager.register(new DateMode());
        mToolManager.register(new ProgrammerMode());
        mToolManager.register(new RelationshipMode());
        mToolManager.init();
        // The kinship tables expand once per process (~30k rule applications per dialect). Start
        // that at the first idle moment after launch: the mode pill puts the tool one tap away,
        // so warming only when it opens let the first key press race the table build.
        Looper.myQueue().addIdleHandler(() -> {
            if (!CalculatorApplication.isInstrumentedTest()) {
                RelationshipMode.preload(this);
            }
            return false;
        });

        // Percent reading survives restarts; apply it before any restored expression evaluates.
        CalculatorExpr.setPercentOfValue(getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .getBoolean(PREF_PERCENT_OF_VALUE, true));

        if (savedInstanceState != null) {
            restoreInstanceState(savedInstanceState);
        } else {
            mCurrentState = CalculatorState.INPUT;
            mEvaluator.clearMain();
            onInverseToggled(false);
        }
        restoreDisplay();
        mHistoryPane=new AdaptiveHistoryPane(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if(mHistoryPane!=null)mHistoryPane.scheduleFit();
        // If HistoryFragment is showing, hide the main Calculator elements from accessibility.
        // This is because Talkback does not use visibility as a cue for RelativeLayout elements,
        // and RelativeLayout is the base class of DragLayout.
        // If we did not do this, it would be possible to traverse to main Calculator elements from
        // HistoryFragment.
        mMainCalculator.setImportantForAccessibility(
                !isHistoryDocked() && mMainCalculator.getCurrentState() == R.id.end_state
                        ? View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                        : View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
    }

    @Override
    protected void onDestroy() {
        if(mFractionResult!=null)mFractionResult.close();
        // Release only this Activity's controls/callbacks; state was copied by onSaveInstanceState.
        if(mToolManager!=null&&mToolManager.isActive())
            mToolManager.getActive().onDeactivate(this);
        super.onDestroy();
    }

    @Override
    protected void onRestoreInstanceState(@NonNull Bundle state) {
        // Restore static calculator views first. Dynamic tool views are then mounted from their
        // real model snapshots, not Android's saved, potentially formatted TextView contents.
        super.onRestoreInstanceState(state);
        mUppercaseNumbers=state.getBoolean(NAME + "_tool_uppercase");
        mToolManager.restoreState(state.getBundle(NAME + "_tools"));
        if(mToolManager.isActive() && ToolId.RELATIONSHIP.equals(mToolManager.getActive().getId()))
            com.android.calculator2.tools.ToolState.restoreSelection(mFormulaText,state.getBundle(NAME + "_tool_selection"));
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        mEvaluator.cancelAll(true);
        outState.putBundle(NAME + "_tools", mToolManager.saveState());
        outState.putBoolean(NAME + "_tool_uppercase",mUppercaseNumbers);
        if(mToolManager.isActive()) outState.putBundle(NAME + "_tool_selection",
                com.android.calculator2.tools.ToolState.selection(mFormulaText));

        super.onSaveInstanceState(outState);
        outState.putInt(KEY_DISPLAY_STATE, mCurrentState.ordinal());
        outState.putCharSequence(KEY_UNPROCESSED_CHARS, mUnprocessedChars);
        ByteArrayOutputStream byteArrayStream = new ByteArrayOutputStream();
        try (ObjectOutput out = new ObjectOutputStream(byteArrayStream)) {
            mEvaluator.saveInstanceState(out);
        } catch (IOException e) {
            // Impossible; No IO involved.
            throw new AssertionError("Impossible IO exception", e);
        }
        outState.putByteArray(KEY_EVAL_STATE, byteArrayStream.toByteArray());
        outState.putBoolean(KEY_INVERSE_MODE, mInverseToggle.isSelected());
        // We must wait for asynchronous writes to complete, since outState may contain
        // references to expressions being written.
        mEvaluator.waitForWrites();
    }

    // Set the state, updating delete label and display colors.
    // This restores display positions on moving to INPUT.
    // But movement/animation for moving to RESULT has already been done.
    private void setState(CalculatorState state) {
        if(state!=CalculatorState.RESULT&&mFractionResult!=null)mFractionResult.clear();
        if (mCurrentState != state) {
            if (state == CalculatorState.INPUT) {
                // We'll explicitly request evaluation from now on.
                mResultText.setShouldEvaluateResult(CalculatorResult.SHOULD_NOT_EVALUATE, null);
                restoreDisplayPositions();
            }
            mCurrentState = state;

            if (mIsOneLine) {
                if (mCurrentState == CalculatorState.RESULT
                        || mCurrentState == CalculatorState.EVALUATE) {
                    mFormulaText.setVisibility(View.VISIBLE);
                    mResultText.setVisibility(View.VISIBLE);
                } else if (mCurrentState == CalculatorState.ERROR) {
                    mFormulaText.setVisibility(View.INVISIBLE);
                    mResultText.setVisibility(View.VISIBLE);
                } else {
                    mFormulaText.setVisibility(View.VISIBLE);
                    mResultText.setVisibility(View.INVISIBLE);
                }
            }

            if (mCurrentState == CalculatorState.ERROR) {
                final int errorColor = ContextCompat.getColor(this,
                        com.google.android.material.R.color.design_default_color_error);
                mFormulaText.setTextColor(errorColor);
                mResultText.setTextColor(errorColor);
            } else if (mCurrentState != CalculatorState.RESULT) {
                mFormulaText.setTextColor(
                        ContextCompat.getColor(this, R.color.display_formula_text_color));
                mResultText.setTextColor(
                        ContextCompat.getColor(this, R.color.display_result_text_color));
            }

            invalidateOptionsMenu();
        }
    }

    public boolean isResultLayout() {
        // Note that ERROR has INPUT, not RESULT layout.
        return mCurrentState == CalculatorState.INIT_FOR_RESULT
                || mCurrentState == CalculatorState.RESULT;
    }

    public boolean isOneLine() {
        return mIsOneLine;
    }

    /**
     * Destroy the evaluator and close the underlying database.
     */
    public void destroyEvaluator() {
        mEvaluator.destroyEvaluator();
    }

    @Override
    public void onActionModeStarted(ActionMode mode) {
        super.onActionModeStarted(mode);
        if (mode.getTag() == CalculatorFormula.TAG_ACTION_MODE) {
            mFormulaContainer.scrollTo(mFormulaText.getRight(), 0);
        }
    }

    /**
     * Stop any active ActionMode or ContextMenu for copy/paste actions.
     * Return true if there was one.
     */
    private boolean stopActionModeOrContextMenu() {
        return mResultText.stopActionModeOrContextMenu()
                || mFormulaText.stopActionModeOrContextMenu();
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
            if (mFormulaText != null && !toolOwnsDisplay()
                    && mCurrentState == CalculatorState.INPUT && !haveUnprocessed()) {
                mPadFormulaStart = mFormulaText.getSelectionStart();
                mPadFormulaEnd = mFormulaText.getSelectionEnd();
            }
            stopActionModeOrContextMenu();

            final HistoryFragment historyFragment = getHistoryFragment();
            if (mMainCalculator.getCurrentState() == R.id.end_state
                && historyFragment != null) {
                historyFragment.stopActionModeOrContextMenu();
            }
        }
        return super.dispatchTouchEvent(e);
    }

    @Override
    public void onBackPressed() {
        HistoryFragment docked=getHistoryFragment();
        if(docked!=null && (isHistoryDocked() || mMainCalculator.getCurrentState()==R.id.end_state)
                && docked.stopActionModeOrContextMenu())return;
        if (!stopActionModeOrContextMenu()) {
            final HistoryFragment historyFragment = getHistoryFragment();
            if (mMainCalculator.getCurrentState() == R.id.end_state
                && historyFragment != null) {
                mMainCalculator.transitionToStart();
                return;
            }
        }
        moveTaskToBack(true);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        // Allow the system to handle special key codes (e.g. "BACK" or "DPAD").
        switch (keyCode) {
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_ESCAPE:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return super.onKeyUp(keyCode, event);
        }

        // Stop the action mode or context menu if it's showing.
        stopActionModeOrContextMenu();

        // While a tool is active, route the common numeric/edit/arithmetic keys through the same
        // pad dispatcher as touch input. Modes that do not implement arithmetic still consume it.
        if (mToolManager != null && mToolManager.isActive()) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_DEL:
                    mToolManager.handlePadClick(R.id.del);
                    return true;
                case KeyEvent.KEYCODE_CLEAR:
                    mToolManager.handlePadClick(R.id.clr);
                    return true;
                case KeyEvent.KEYCODE_NUMPAD_DOT:
                case KeyEvent.KEYCODE_PERIOD:
                    mToolManager.handlePadClick(R.id.dec_point);
                    return true;
                case KeyEvent.KEYCODE_NUMPAD_ENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_EQUALS:
                    mToolManager.handlePadClick(R.id.eq);
                    return true;
                case KeyEvent.KEYCODE_NUMPAD_ADD:
                case KeyEvent.KEYCODE_PLUS:
                    mToolManager.handlePadClick(R.id.op_add);
                    return true;
                case KeyEvent.KEYCODE_NUMPAD_SUBTRACT:
                case KeyEvent.KEYCODE_MINUS:
                    mToolManager.handlePadClick(R.id.op_sub);
                    return true;
                case KeyEvent.KEYCODE_NUMPAD_MULTIPLY:
                case KeyEvent.KEYCODE_STAR:
                    mToolManager.handlePadClick(R.id.op_mul);
                    return true;
                case KeyEvent.KEYCODE_NUMPAD_DIVIDE:
                case KeyEvent.KEYCODE_SLASH:
                    mToolManager.handlePadClick(R.id.op_div);
                    return true;
                default:
                    int digit = -1;
                    if (keyCode >= KeyEvent.KEYCODE_0 && keyCode <= KeyEvent.KEYCODE_9) {
                        digit = keyCode - KeyEvent.KEYCODE_0;
                    } else if (keyCode >= KeyEvent.KEYCODE_NUMPAD_0 && keyCode <= KeyEvent.KEYCODE_NUMPAD_9) {
                        digit = keyCode - KeyEvent.KEYCODE_NUMPAD_0;
                    }
                    if (digit != -1) {
                        int[] digitIds = {
                            R.id.digit_0, R.id.digit_1, R.id.digit_2,
                            R.id.digit_3, R.id.digit_4, R.id.digit_5,
                            R.id.digit_6, R.id.digit_7, R.id.digit_8,
                            R.id.digit_9
                        };
                        mToolManager.handlePadClick(digitIds[digit]);
                    }
                    // Silently consume keys the active tool does not support (scientific
                    // functions, brackets, and so on).
                    return true;
            }
        }

        // Always cancel unrequested in-progress evaluation of the main expression, so that
        // we don't have to worry about subsequent asynchronous completion.
        // Requested in-progress evaluations are handled below.
        cancelUnrequested();

        switch (keyCode) {
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_DPAD_CENTER:
                onEquals();
                return true;
            case KeyEvent.KEYCODE_DEL:
                onDelete();
                return true;
            case KeyEvent.KEYCODE_CLEAR:
                onClear();
                return true;
            default:
                cancelIfEvaluating(false);
                final int raw = event.getKeyCharacterMap().get(keyCode, event.getMetaState());
                if ((raw & KeyCharacterMap.COMBINING_ACCENT) != 0) {
                    return true; // discard
                }
                // Try to discard non-printing characters and the like.
                // The user will have to explicitly delete other junk that gets past us.
                if (Character.isIdentifierIgnorable(raw) || Character.isWhitespace(raw)) {
                    return true;
                }
                char c = (char) raw;
                if (c == '=') {
                    onEquals();
                } else {
                    addChars(String.valueOf(c), true);
                    redisplayAfterFormulaChange();
                }
                return true;
        }
    }

    /**
     * Invoked whenever the inverse button is toggled to update the UI.
     *
     * @param showInverse {@code true} if inverse functions should be shown
     */
    private void onInverseToggled(boolean showInverse) {
        mInverseToggle.setSelected(showInverse);
        if (showInverse) {
            mInverseToggle.setContentDescription(getString(R.string.desc_inv_on));
            for (View invertibleButton : mInvertibleButtons) {
                invertibleButton.setVisibility(View.GONE);
            }
            for (View inverseButton : mInverseButtons) {
                inverseButton.setVisibility(View.VISIBLE);
            }
        } else {
            mInverseToggle.setContentDescription(getString(R.string.desc_inv_off));
            for (View invertibleButton : mInvertibleButtons) {
                invertibleButton.setVisibility(View.VISIBLE);
            }
            for (View inverseButton : mInverseButtons) {
                inverseButton.setVisibility(View.GONE);
            }
        }
        if(mRemainingKeypadLayout!=null)mRemainingKeypadLayout.refreshVisibleKeys();
    }

    /**
     * Invoked whenever the deg/rad mode may have changed to update the UI. Note that the mode has
     * not necessarily actually changed where this is invoked.
     *
     * @param degreeMode {@code true} if in degree mode
     */
    private void onModeChanged(boolean degreeMode) {
        if (degreeMode) {
            mModeView.setText(R.string.mode_deg);
            mModeView.setContentDescription(getString(R.string.desc_mode_deg));

            mModeToggle.setText(R.string.mode_rad);
            mModeToggle.setContentDescription(getString(R.string.desc_switch_rad));
        } else {
            mModeView.setText(R.string.mode_rad);
            mModeView.setContentDescription(getString(R.string.desc_mode_rad));

            mModeToggle.setText(R.string.mode_deg);
            mModeToggle.setContentDescription(getString(R.string.desc_switch_deg));
        }
    }

    private void removeHistoryFragment() {
        // Keep the one fragment and its list state in the zero-height modal host.
        // Moving to/from the sidebar must not create another history page/backstack entry.
        HistoryFragment history=getHistoryFragment();
        if(history!=null){history.stopActionModeOrContextMenu();history.captureScroll();}

        // When HistoryFragment is hidden, the main Calculator is important for accessibility again.
        mMainCalculator.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
    }

    /**
     * Switch to INPUT from RESULT state in response to input of the specified button_id.
     * View.NO_ID is treated as an incomplete function id.
     */
    private void switchToInput(int button_id) {
        if (KeyMaps.isBinary(button_id) || KeyMaps.isSuffix(button_id)) {
            mEvaluator.collapse(mEvaluator.getMaxIndex() /* Most recent history entry */);
        } else {
            announceClearedForAccessibility();
            mEvaluator.clearMain();
        }
        setState(CalculatorState.INPUT);
    }

    // Add the given button id to input expression.
    // If appropriate, clear the expression before doing so.
    private void addKeyToExpr(int id) {
        if (mCurrentState == CalculatorState.ERROR) {
            setState(CalculatorState.INPUT);
        } else if (mCurrentState == CalculatorState.RESULT) {
            switchToInput(id);
        }
        if (!mEvaluator.append(id)) {
            // TODO: Some user visible feedback?
        }
    }

    /**
     * Add the given button id to input expression, assuming it was explicitly
     * typed/touched.
     * We perform slightly more aggressive correction than in pasted expressions.
     */
    private void addExplicitKeyToExpr(int id) {
        if (mCurrentState == CalculatorState.INPUT && id == R.id.op_sub) {
            mEvaluator.getExpr(Evaluator.MAIN_INDEX).removeTrailingAdditiveOperators();
        }
        addKeyToExpr(id);
    }

    public void evaluateInstantIfNecessary() {
        if (mCurrentState == CalculatorState.INPUT
                && mEvaluator.getExpr(Evaluator.MAIN_INDEX).hasInterestingOps()) {
            mEvaluator.evaluateAndNotify(Evaluator.MAIN_INDEX, this, mResultText);
        }
    }

    private void redisplayAfterFormulaChange() {
        // TODO: Could do this more incrementally.
        redisplayFormula();
        setState(CalculatorState.INPUT);
        mResultText.clear();
        if (haveUnprocessed()) {
            // Force reevaluation when text is deleted, even if expression is unchanged.
            mEvaluator.touch();
        } else {
            evaluateInstantIfNecessary();
        }
    }

    public void onButtonClick(View view) {
        final int editStart = mPadFormulaStart >= 0
                ? mPadFormulaStart : mFormulaText.getSelectionStart();
        final int editEnd = mPadFormulaEnd >= 0
                ? mPadFormulaEnd : mFormulaText.getSelectionEnd();
        mPadFormulaStart = mPadFormulaEnd = -1;
        // Any animation is ended before we get here.
        stopActionModeOrContextMenu();

        // See onKey above for the rationale behind some of the behavior below:
        cancelUnrequested();

        // When a non-calculator tool is active, the numeric pad drives the tool instead of
        // the engine; the manager consumes the press in that case.
        if (mToolManager != null && mToolManager.handlePadClick(view.getId())) {
            return;
        }

        final int id = view.getId();
        final boolean expressionKey = CalculatorExpr.isExpressionKey(id);
        if (mCurrentState == CalculatorState.INPUT && !haveUnprocessed()
                && editStart >= 0 && editEnd >= 0
                && (editStart != mFormulaText.length() || editEnd != editStart)
                && (expressionKey || id == R.id.del)) {
            int caret = mEvaluator.editAtDisplay(editStart, editEnd, id, id == R.id.del);
            if (caret >= 0) {
                redisplayAfterFormulaChange();
                Selection.setSelection((Spannable) mFormulaText.getText(), caret);
            }
            return;
        }
        if (id == R.id.eq) {
            onEquals();
        } else if (id == R.id.del) {
            onDelete();
        } else if (id == R.id.clr) {
            onClear();
        } else if (id == R.id.toggle_inv) {
            final boolean selected = !mInverseToggle.isSelected();
            mInverseToggle.setSelected(selected);
            onInverseToggled(selected);
            if (mCurrentState == CalculatorState.RESULT) {
                mResultText.redisplay();   // In case we cancelled reevaluation.
            }
        } else if (id == R.id.toggle_mode) {
            cancelIfEvaluating(false);
            final boolean mode = !mEvaluator.getDegreeMode(Evaluator.MAIN_INDEX);
            if (mCurrentState == CalculatorState.RESULT
                    && mEvaluator.getExpr(Evaluator.MAIN_INDEX).hasTrigFuncs()) {
                // Capture current result evaluated in old mode.
                mEvaluator.collapse(mEvaluator.getMaxIndex());
                redisplayFormula();
            }
            // In input mode, we reinterpret already entered trig functions.
            mEvaluator.setDegreeMode(mode);
            onModeChanged(mode);
            setState(CalculatorState.INPUT);
            mResultText.clear();
            if (!haveUnprocessed()) {
                evaluateInstantIfNecessary();
            }
            return;
        } else if (id == R.id.paren) {
            // If we just added a function or left paren, add another.
            // If we don't have any open parentheses, add a left one.
            // If we end with a digit, symbolic constant, right parenthesis, or suffix operator, add
            // a right one.
            // If we end with an operator, add a left one.
            if (!mEvaluator.getExpr(Evaluator.MAIN_INDEX).hasTrailingLeftParen() &&
                    mEvaluator.getExpr(Evaluator.MAIN_INDEX).hasOpenParentheses() &&
                    (mEvaluator.getExpr(Evaluator.MAIN_INDEX).hasTrailingRightParen() ||
                            mEvaluator.getExpr(Evaluator.MAIN_INDEX).hasTrailingConstant() ||
                            mEvaluator.getExpr(Evaluator.MAIN_INDEX).hasTrailingSuffix()))
                addExplicitKeyToExpr(R.id.rparen);
            else
                addExplicitKeyToExpr(R.id.lparen);
            redisplayAfterFormulaChange();
        } else {
            cancelIfEvaluating(false);
            if (haveUnprocessed()) {
                // For consistency, append as uninterpreted characters.
                // This may actually be useful for a left parenthesis.
                addChars(KeyMaps.toString(this, id), true);
            } else {
                addExplicitKeyToExpr(id);
                redisplayAfterFormulaChange();
            }
        }
    }

    void redisplayFormula() {
        SpannableStringBuilder formula
                = mEvaluator.getExpr(Evaluator.MAIN_INDEX).toSpannableStringBuilder(this);
        if (mUnprocessedChars != null) {
            // Add and highlight characters we couldn't process.
            formula.append(mUnprocessedChars, mUnprocessedColorSpan,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        mFormulaText.changeTextTo(formula);
        if (mFormulaText.getText() instanceof Spannable) {
            Selection.setSelection((Spannable) mFormulaText.getText(), formula.length());
        }
        mFormulaText.setContentDescription(TextUtils.isEmpty(formula)
                ? getString(R.string.desc_formula) : null);
    }

    @Override
    public boolean onLongClick(View view) {
        if (view.getId() == R.id.del) {
            // A tool that owns the display handles its own long-press: it clears the tool's whole
            // input (the kinship chain, a converter's expression, ...), matching its AC key. The
            // calculator's clear below is a no-op there, which is why this gesture used to do
            // nothing at all while a tool was active.
            if (mToolManager != null && mToolManager.handlePadLongClick(R.id.del)) {
                return true;
            }
            onClear();
            return true;
        }
        return false;
    }


    // Initial evaluation completed successfully.  Initiate display.
    public void onEvaluate(long index, int initDisplayPrec, int msd, int leastDigPos,
            String truncatedWholeNumber) {
        if (index != Evaluator.MAIN_INDEX) {
            throw new AssertionError("Unexpected evaluation result index\n");
        }
        // A calculator evaluation may finish just after the user selects another tool. That
        // result belongs to the calculator, not to the display now owned by the tool.
        if (toolOwnsDisplay()) {
            return;
        }

        // Invalidate any options that may depend on the current result.
        invalidateOptionsMenu();

        mResultText.onEvaluate(index, initDisplayPrec, msd, leastDigPos, truncatedWholeNumber);
        if (mCurrentState != CalculatorState.INPUT) {
            // In EVALUATE, INIT, RESULT, or INIT_FOR_RESULT state.
            onResult(mCurrentState == CalculatorState.INIT_FOR_RESULT
                    || mCurrentState == CalculatorState.RESULT /* previously preserved */);
        }
    }

    // Reset state to reflect evaluator cancellation.  Invoked by evaluator.
    public void onCancelled(long index) {
        // Cancellation is asynchronous. Do not let its callback clear a tool result rendered
        // after the calculator evaluation was cancelled during the mode hand-off.
        if (toolOwnsDisplay()) {
            return;
        }
        // Index is Evaluator.MAIN_INDEX. We should be in EVALUATE state.
        setState(CalculatorState.INPUT);
        mResultText.onCancelled(index);
    }

    // Reevaluation completed; ask result to redisplay current value.
    public void onReevaluate(long index) {
        // Index is Evaluator.MAIN_INDEX.
        if (toolOwnsDisplay()) {
            return;
        }
        mResultText.onReevaluate(index);
    }

    @Override
    public void onTextSizeChanged(final TextView textView, float oldSize) {
        if (mCurrentState != CalculatorState.INPUT) {
            // Only animate text changes that occur from user input.
            return;
        }

        // Calculate the values needed to perform the scale and translation animations,
        // maintaining the same apparent baseline for the displayed text.
        final float textScale = oldSize / textView.getTextSize();
        final float translationX = (1.0f - textScale) *
                (textView.getWidth() / 2.0f - textView.getPaddingEnd());
        final float translationY = (1.0f - textScale) *
                (textView.getHeight() / 2.0f - textView.getPaddingBottom());

        final AnimatorSet animatorSet = new AnimatorSet();
        animatorSet.playTogether(
                ObjectAnimator.ofFloat(textView, View.SCALE_X, textScale, 1.0f),
                ObjectAnimator.ofFloat(textView, View.SCALE_Y, textScale, 1.0f),
                ObjectAnimator.ofFloat(textView, View.TRANSLATION_X, translationX, 0.0f),
                ObjectAnimator.ofFloat(textView, View.TRANSLATION_Y, translationY, 0.0f));
        animatorSet.setDuration(getResources().getInteger(android.R.integer.config_mediumAnimTime));
        animatorSet.setInterpolator(new AccelerateDecelerateInterpolator());
        animatorSet.start();
    }

    /**
     * Cancel any in-progress explicitly requested evaluations.
     * @param quiet suppress pop-up message.  Explicit evaluation can change the expression
                    value, and certainly changes the display, so it seems reasonable to warn.
     * @return      true if there was such an evaluation
     */
    private boolean cancelIfEvaluating(boolean quiet) {
        if (mCurrentState == CalculatorState.EVALUATE) {
            mEvaluator.cancel(Evaluator.MAIN_INDEX, quiet);
            return true;
        } else {
            return false;
        }
    }


    private void cancelUnrequested() {
        if (mCurrentState == CalculatorState.INPUT) {
            mEvaluator.cancel(Evaluator.MAIN_INDEX, true);
        }
    }

    private boolean haveUnprocessed() {
        return mUnprocessedChars != null && !mUnprocessedChars.isEmpty();
    }

    private void onEquals() {
        // Ignore if in non-INPUT state, or if there are no operators.
        if (mCurrentState == CalculatorState.INPUT) {
            if (haveUnprocessed()) {
                setState(CalculatorState.EVALUATE);
                onError(Evaluator.MAIN_INDEX, R.string.error_syntax);
            } else if (!mEvaluator.getExpr(Evaluator.MAIN_INDEX).isEmpty()) {
                setState(CalculatorState.EVALUATE);
                mEvaluator.requireResult(Evaluator.MAIN_INDEX, this, mResultText);
            }
        }
    }

    private void onDelete() {
        // Delete works like backspace; remove the last character or operator from the expression.
        // Note that we handle keyboard delete exactly like the delete button.  For
        // example the delete button can be used to delete a character from an incomplete
        // function name typed on a physical keyboard.
        // This should be impossible in RESULT state.
        // If there is an in-progress explicit evaluation, just cancel it and return.
        if (cancelIfEvaluating(false)) return;
        setState(CalculatorState.INPUT);
        if (haveUnprocessed()) {
            mUnprocessedChars = mUnprocessedChars.substring(0, mUnprocessedChars.length() - 1);
        } else {
            mEvaluator.delete();
        }
        if (mEvaluator.getExpr(Evaluator.MAIN_INDEX).isEmpty() && !haveUnprocessed()) {
            // Resulting formula won't be announced, since it's empty.
            announceClearedForAccessibility();
        }
        redisplayAfterFormulaChange();
    }

    private void announceClearedForAccessibility() {
        mResultText.announceForAccessibility(getResources().getString(R.string.cleared));
    }

    public void onClearEnd() {
         mUnprocessedChars = null;
         mResultText.clear();
         mEvaluator.clearMain();
         setState(CalculatorState.INPUT);
         redisplayFormula();
    }

    private void onClear() {
        if (mEvaluator.getExpr(Evaluator.MAIN_INDEX).isEmpty() && !haveUnprocessed()) {
            return;
        }
        cancelIfEvaluating(true);
        announceClearedForAccessibility();
        onClearEnd();
    }

    // Evaluation encountered en error.  Display the error.
    @Override
    public void onError(final long index, final int errorResourceId) {
        if (index != Evaluator.MAIN_INDEX) {
            throw new AssertionError("Unexpected error source");
        }
        if (toolOwnsDisplay()) {
            return;
        }
        if (mCurrentState == CalculatorState.EVALUATE) {
            mResultText.announceForAccessibility(getResources().getString(errorResourceId));
            setState(CalculatorState.ERROR);
            mResultText.onError(index, errorResourceId);
        } else if (mCurrentState == CalculatorState.INIT
                || mCurrentState == CalculatorState.INIT_FOR_RESULT /* very unlikely */) {
            setState(CalculatorState.ERROR);
            mResultText.onError(index, errorResourceId);
        } else {
            mResultText.clear();
        }
    }

    // Result window now remains translated in the top slot while the result is displayed.
    // (We convert it back to formula use only when the user provides new input.)
    // Historical note: In the Lollipop version, this invisibly and instantaneously moved
    // formula and result displays back at the end of the animation.  We no longer do that,
    // so that we can continue to properly support scrolling of the result.
    // We assume the result already contains the text to be expanded.
    private void onResult(boolean resultWasPreserved) {
        if (resultWasPreserved) {
            // Result was previously addded to history.
            mEvaluator.represerve();
        } else {
            // Add current result to history.
            mEvaluator.preserve(Evaluator.MAIN_INDEX, true);
        }

        positionCompletedResult();
        setState(CalculatorState.RESULT);
        refreshFractionResult();
        refreshHistory();
    }

    private boolean isFractionDisplayEnabled() {
        return getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getBoolean(PREF_SHOW_FRACTION, false);
    }

    /** Display-only refresh: do not evaluate, preserve history, or change calculator state. */
    private void refreshFractionResult() {
        if (mFractionResult == null) return;
        if (!isFractionDisplayEnabled() || mCurrentState != CalculatorState.RESULT || toolOwnsDisplay()) {
            mFractionResult.clear();
            return;
        }
        final UnifiedReal exactResult = mEvaluator.getResult(Evaluator.MAIN_INDEX);
        mFractionResult.show(exactResult, () -> isFractionDisplayEnabled()
                && mCurrentState == CalculatorState.RESULT && !toolOwnsDisplay()
                && mEvaluator.getResult(Evaluator.MAIN_INDEX) == exactResult
                && !isFinishing() && !isDestroyed());
    }

    /** Reapply only geometry after the auxiliary row changes shared display height. */
    private void positionCompletedResult() {
        // Calculate the textSize that would be used to display the result in the formula.
        // For scrollable results just use the minimum textSize to maximize the number of digits
        // that are visible on screen.
        float textSize = mFormulaText.getMinimumTextSize();
        if (!mResultText.isScrollable()) {
            textSize = mFormulaText.getVariableTextSize(mResultText.getText().toString());
        }

        // Scale the result to match the calculated textSize, minimizing the jump-cut transition
        // when a result is reused in a subsequent expression.
        final float resultScale = textSize / mResultText.getTextSize();

        // Set the result's pivot to match its gravity.
        mResultText.setPivotX(mResultText.getWidth() - mResultText.getPaddingRight());
        mResultText.setPivotY(mResultText.getHeight() - mResultText.getPaddingBottom());

        // Calculate the necessary translations so the result takes the place of the formula and
        // the formula moves off the top of the screen.
        final float resultTranslationY = (mFormulaContainer.getBottom() - mResultText.getBottom())
                - (mFormulaText.getPaddingBottom() - mResultText.getPaddingBottom());
        float formulaTranslationY = -mFormulaContainer.getBottom();
        if (mIsOneLine) {
            // Position the result text.
            mResultText.setY(mResultText.getBottom());
            formulaTranslationY = -(findViewById(R.id.toolbar).getBottom()
                    + mFormulaContainer.getBottom());
        }

        // Change the result's textColor to match the formula.
        final int formulaTextColor = mFormulaText.getCurrentTextColor();

        mResultText.setScaleX(resultScale);
        mResultText.setScaleY(resultScale);
        mResultText.setTranslationY(resultTranslationY);
        mResultText.setTextColor(formulaTextColor);
        mFormulaContainer.setTranslationY(formulaTranslationY);
    }

    // Restore positions of the formula and result displays back to their original,
    // pre-animation state.
    private void restoreDisplayPositions() {
        // Clear result.
        mResultText.setText("");
        // Reset all of the values modified during the animation.
        mResultText.setScaleX(1.0f);
        mResultText.setScaleY(1.0f);
        mResultText.setTranslationX(0.0f);
        mResultText.setTranslationY(0.0f);
        mFormulaContainer.setTranslationY(0.0f);

        mFormulaText.requestFocus();
    }

    @Override
    public void onClick(AlertDialogFragment fragment, int which) {
        if (which == DialogInterface.BUTTON_POSITIVE) {
            if (HistoryFragment.CLEAR_DIALOG_TAG.equals(fragment.getTag())) {
                // TODO: Try to preserve the current, saved, and memory expressions. How should we
                // handle expressions to which they refer?
                HistoryFragment history=getHistoryFragment();
                if(history!=null)history.prepareForClear();
                mEvaluator.clearEverything();
                // TODO: It's not clear what we should really do here. This is an initial hack.
                if(!toolOwnsDisplay())onClearEnd();
                mEvaluatorCallback.onMemoryStateChanged();
                refreshHistory();
                if(!isHistoryDocked())mMainCalculator.transitionToStart();
            } else if (Evaluator.TIMEOUT_DIALOG_TAG.equals(fragment.getTag())) {
                // Timeout extension request.
                mEvaluator.setLongTimeout();
            } else {
                Log.e(TAG, "Unknown AlertDialogFragment click:" + fragment.getTag());
            }
        }
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        super.onCreateOptionsMenu(menu);

        getMenuInflater().inflate(R.menu.activity_calculator, menu);
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        super.onPrepareOptionsMenu(menu);

        final MenuItem showFraction = menu.findItem(R.id.menu_show_fraction);
        showFraction.setVisible(!toolOwnsDisplay());
        showFraction.setChecked(isFractionDisplayEnabled());

        menu.findItem(R.id.menu_history).setVisible(!isHistoryDocked());
        // Show the leading option when displaying a result.
        menu.findItem(R.id.menu_leading).setVisible(mCurrentState == CalculatorState.RESULT);

        // Show the fraction option when displaying a rational result.
        boolean visible = mCurrentState == CalculatorState.RESULT;
        final UnifiedReal mainResult = mEvaluator.getResult(Evaluator.MAIN_INDEX);
        // mainResult should never be null, but it happens. Check as a workaround to protect
        // against crashes until we find the root cause (b/34763650).
        visible &= mainResult != null && mainResult.exactlyDisplayable();
        menu.findItem(R.id.menu_fraction).setVisible(visible);

        final ToolMode activeTool = mToolManager == null ? null : mToolManager.getActive();
        final boolean currencyActive = activeTool != null
                && com.android.calculator2.tools.ToolId.CURRENCY.equals(activeTool.getId());

        // Currency network settings only make sense while the currency converter is visible.
        final MenuItem autoUpdate = menu.findItem(R.id.menu_auto_update_rates);
        if (autoUpdate != null) {
            autoUpdate.setVisible(currencyActive);
            autoUpdate.setChecked(ExchangeRateRepository.isAutoUpdateEnabled(this));
        }

        // Units and Currency can optionally show one additional conversion output row.
        final MenuItem secondConversion = menu.findItem(R.id.menu_second_conversion);
        if (secondConversion != null) {
            final boolean supported = activeTool != null
                    && activeTool.supportsSecondaryOutput();
            secondConversion.setVisible(supported);
            secondConversion.setChecked(supported
                    && activeTool.isSecondaryOutputEnabled());
        }

        // Percent semantics belong to the calculator itself; tools consume the % key themselves.
        // The base calculator counts as an active tool mode, so "no tool" is isActive() == false,
        // not getActive() == null (which never happens once the ToolManager is initialised).
        final MenuItem percentOfValue = menu.findItem(R.id.menu_percent_of_value);
        if (percentOfValue != null) {
            percentOfValue.setVisible(mToolManager == null || !mToolManager.isActive());
            percentOfValue.setChecked(CalculatorExpr.isPercentOfValue());
        }

        // The kinship tool speaks either North or South Chinese; pick exactly one.
        // Programmer register conversion options: a second set behind the overflow menu.
        final ProgrammerMode programmer = activeTool instanceof ProgrammerMode
                ? (ProgrammerMode) activeTool : null;
        final int width = programmer == null ? 64 : programmer.getWidthBits();
        final MenuItem width8 = menu.findItem(R.id.menu_programmer_width_8);
        final MenuItem width16 = menu.findItem(R.id.menu_programmer_width_16);
        final MenuItem width32 = menu.findItem(R.id.menu_programmer_width_32);
        final MenuItem width64 = menu.findItem(R.id.menu_programmer_width_64);
        final MenuItem unsignedItem = menu.findItem(R.id.menu_programmer_unsigned);
        width8.setVisible(programmer != null);
        width16.setVisible(programmer != null);
        width32.setVisible(programmer != null);
        width64.setVisible(programmer != null);
        unsignedItem.setVisible(programmer != null);
        width8.setChecked(width == 8);
        width16.setChecked(width == 16);
        width32.setChecked(width == 32);
        width64.setChecked(width == 64);
        unsignedItem.setChecked(programmer != null && programmer.isUnsigned());

        final RelationshipMode kinship = activeTool instanceof RelationshipMode
                ? (RelationshipMode) activeTool : null;
        final MenuItem north = menu.findItem(R.id.menu_relationship_north);
        if (north != null) {
            north.setVisible(kinship != null);
            north.setChecked(kinship != null
                    && kinship.getDialect() == RelationshipCalculator.Dialect.NORTH);
        }
        final MenuItem south = menu.findItem(R.id.menu_relationship_south);
        if (south != null) {
            south.setVisible(kinship != null);
            south.setChecked(kinship != null
                    && kinship.getDialect() == RelationshipCalculator.Dialect.SOUTH);
        }

        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int itemId = item.getItemId();
        if (itemId == R.id.menu_show_fraction) {
            final boolean enabled = !isFractionDisplayEnabled();
            getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                    .putBoolean(PREF_SHOW_FRACTION, enabled).apply();
            item.setChecked(enabled);
            refreshFractionResult();
            return true;
        } else if (itemId == R.id.menu_history) {
            requestHistory();
            return true;
        } else if (itemId == R.id.menu_leading) {
            displayFull();
            return true;
        } else if (itemId == R.id.menu_fraction) {
            displayFraction();
            return true;
        } else if (itemId == R.id.menu_percent_of_value) {
            final boolean ofValue = !CalculatorExpr.isPercentOfValue();
            CalculatorExpr.setPercentOfValue(ofValue);
            getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                    .edit().putBoolean(PREF_PERCENT_OF_VALUE, ofValue).apply();
            item.setChecked(ofValue);
            // Re-read what is on screen under the new semantics instead of waiting for a key.
            if (mEvaluator.getExpr(Evaluator.MAIN_INDEX).hasInterestingOps()) {
                mEvaluator.touch();
                mEvaluator.evaluateAndNotify(Evaluator.MAIN_INDEX, this, mResultText);
            }
            return true;
        } else if (itemId == R.id.menu_licenses) {
            startActivity(new Intent(this, Licenses.class));
            return true;
        } else if (itemId == R.id.menu_second_conversion) {
            final ToolMode activeTool = mToolManager == null ? null : mToolManager.getActive();
            if (activeTool != null && activeTool.supportsSecondaryOutput()) {
                final boolean enabled = !activeTool.isSecondaryOutputEnabled();
                activeTool.setSecondaryOutputEnabled(enabled);
                item.setChecked(enabled);
                return true;
            }
        } else if (itemId == R.id.menu_auto_update_rates) {
            final boolean enabled = !ExchangeRateRepository.isAutoUpdateEnabled(this);
            ExchangeRateRepository.setAutoUpdateEnabled(this, enabled);
            item.setChecked(enabled);
            return true;
        } else if (itemId == R.id.menu_programmer_width_8
                || itemId == R.id.menu_programmer_width_16
                || itemId == R.id.menu_programmer_width_32
                || itemId == R.id.menu_programmer_width_64) {
            final ToolMode active = mToolManager == null ? null : mToolManager.getActive();
            if (active instanceof ProgrammerMode) {
                final int bits = itemId == R.id.menu_programmer_width_8 ? 8
                        : itemId == R.id.menu_programmer_width_16 ? 16
                        : itemId == R.id.menu_programmer_width_32 ? 32 : 64;
                ((ProgrammerMode) active).setWidthBits(bits);
                item.setChecked(true);
                return true;
            }
        } else if (itemId == R.id.menu_programmer_unsigned) {
            final ToolMode active = mToolManager == null ? null : mToolManager.getActive();
            if (active instanceof ProgrammerMode) {
                final boolean unsigned = !item.isChecked();
                ((ProgrammerMode) active).setUnsigned(unsigned);
                item.setChecked(unsigned);
                return true;
            }
        } else if (itemId == R.id.menu_relationship_north
                || itemId == R.id.menu_relationship_south) {
            final ToolMode activeTool = mToolManager == null ? null : mToolManager.getActive();
            if (activeTool instanceof RelationshipMode) {
                ((RelationshipMode) activeTool).setDialect(
                        itemId == R.id.menu_relationship_north
                                ? RelationshipCalculator.Dialect.NORTH
                                : RelationshipCalculator.Dialect.SOUTH);
                item.setChecked(true);
                return true;
            }
        }
        return super.onOptionsItemSelected(item);
    }

    /**
     * Change evaluation state to one that's friendly to the history fragment.
     * Return false if that was not easily possible.
     */
    private boolean prepareForHistory() {
        if (mCurrentState == CalculatorState.EVALUATE) {
            // Cancel current evaluation
            cancelIfEvaluating(true /* quiet */ );
            setState(CalculatorState.INPUT);
            return true;
        } else if (mCurrentState == CalculatorState.INIT) {
            // Easiest to just refuse.  Otherwise we can see a state change
            // while in history mode, which causes all sorts of problems.
            // TODO: Consider other alternatives. If we're just doing the decimal conversion
            // at the end of an evaluation, we could treat this as RESULT state.
            return false;
        }
        // We should be in INPUT, INIT_FOR_RESULT, RESULT, or ERROR state.
        return true;
    }

    HistoryFragment getHistoryFragment() {
        final FragmentManager manager = getSupportFragmentManager();
        if (manager == null || manager.isDestroyed()) {
            return null;
        }
        final Fragment fragment = manager.findFragmentByTag(HistoryFragment.TAG);
        return fragment == null || fragment.isRemoving() ? null : (HistoryFragment) fragment;
    }

    private void createHistoryFragment() {
        FragmentManager manager=getSupportFragmentManager();
        if(manager.isDestroyed()||manager.isStateSaved()||getHistoryFragment()!=null)return;
        manager.beginTransaction().add(R.id.history_frame,new HistoryFragment(),HistoryFragment.TAG).commitNow();
    }

    private void showHistoryFragment() {
        if(isHistoryDocked()){ensureDockedHistory();return;}
        if(!prepareForHistory())return;
        stopActionModeOrContextMenu();
        createHistoryFragment();
        HistoryFragment history=getHistoryFragment();
        if(history!=null){history.refreshHistory();history.restoreScroll();}
        if(mHistoryPane!=null)mHistoryPane.scheduleFit();
        mMainCalculator.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
    }

    private void displayMessage(String title, String message) {
        AlertDialogFragment.showMessageDialog(this, title, message, null, null /* tag */);
    }

    private void displayFraction() {
        UnifiedReal result = mEvaluator.getResult(Evaluator.MAIN_INDEX);
        displayMessage(getString(R.string.menu_fraction),
                KeyMaps.translateResult(result.toNiceString()));
    }

    // Display full result to currently evaluated precision
    private void displayFull() {
        Resources res = getResources();
        String msg = mResultText.getFullText(true /* withSeparators */) + " ";
        if (mResultText.fullTextIsExact()) {
            msg += res.getString(R.string.exact);
        } else {
            msg += res.getString(R.string.approximate);
        }
        displayMessage(getString(R.string.menu_leading), msg);
    }

    /**
     * Add input characters to the end of the expression.
     * Map them to the appropriate button pushes when possible.  Leftover characters
     * are added to mUnprocessedChars, which is presumed to immediately precede the newly
     * added characters.
     * @param moreChars characters to be added
     * @param explicit these characters were explicitly typed by the user, not pasted
     */
    private void addChars(String moreChars, boolean explicit) {
        if (mUnprocessedChars != null) {
            moreChars = mUnprocessedChars + moreChars;
        }
        int current = 0;
        int len = moreChars.length();
        boolean lastWasDigit = false;
        if (mCurrentState == CalculatorState.RESULT && len != 0) {
            // Clear display immediately for incomplete function name.
            switchToInput(KeyMaps.keyForChar(moreChars.charAt(current)));
        }
        char groupingSeparator = KeyMaps.translateResult(",").charAt(0);
        while (current < len) {
            char c = moreChars.charAt(current);
            if (Character.isSpaceChar(c) || c == groupingSeparator) {
                ++current;
                continue;
            }
            int k = KeyMaps.keyForChar(c);
            if (!explicit) {
                int expEnd;
                if (lastWasDigit && current !=
                        (expEnd = Evaluator.exponentEnd(moreChars, current))) {
                    // Process scientific notation with 'E' when pasting, in spite of ambiguity
                    // with base of natural log.
                    // Otherwise the 10^x key is the user's friend.
                    mEvaluator.addExponent(moreChars, current, expEnd);
                    current = expEnd;
                    lastWasDigit = false;
                    continue;
                } else {
                    boolean isDigit = KeyMaps.digVal(k) != KeyMaps.NOT_DIGIT;
                    if (current == 0 && (isDigit || k == R.id.dec_point)
                            && mEvaluator.getExpr(Evaluator.MAIN_INDEX).hasTrailingConstant()) {
                        // Refuse to concatenate pasted content to trailing constant.
                        // This makes pasting of calculator results more consistent, whether or
                        // not the old calculator instance is still around.
                        addKeyToExpr(R.id.op_mul);
                    }
                    lastWasDigit = (isDigit || lastWasDigit && k == R.id.dec_point);
                }
            }
            if (k != View.NO_ID) {
                if (explicit) {
                    addExplicitKeyToExpr(k);
                } else {
                    addKeyToExpr(k);
                }
                if (Character.isSurrogate(c)) {
                    current += 2;
                } else {
                    ++current;
                }
                continue;
            }
            int f = KeyMaps.funForString(moreChars, current);
            if (f != View.NO_ID) {
                if (explicit) {
                    addExplicitKeyToExpr(f);
                } else {
                    addKeyToExpr(f);
                }
                if (f == R.id.op_sqrt) {
                    // Square root entered as function; don't lose the parenthesis.
                    addKeyToExpr(R.id.lparen);
                }
                current = moreChars.indexOf('(', current) + 1;
                continue;
            }
            // There are characters left, but we can't convert them to button presses.
            mUnprocessedChars = moreChars.substring(current);
            redisplayAfterFormulaChange();
            return;
        }
        mUnprocessedChars = null;
        redisplayAfterFormulaChange();
    }

    private void clearIfNotInputState() {
        if (mCurrentState == CalculatorState.ERROR
                || mCurrentState == CalculatorState.RESULT) {
            setState(CalculatorState.INPUT);
            mEvaluator.clearMain();
        }
    }

    /**
     * Since we only support LTR format, using the RTL comma does not make sense.
     */
    private String getDecimalSeparator() {
        final char defaultSeparator = DecimalFormatSymbols.getInstance().getDecimalSeparator();
        final char rtlComma = '\u066b';
        return defaultSeparator == rtlComma ? "," : String.valueOf(defaultSeparator);
    }

    /**
     * Clean up animation for context menu.
     */
    @Override
    public void onContextMenuClosed(Menu menu) {
        stopActionModeOrContextMenu();
    }

    // ===================== Tool bar integration (ToolHost) =====================

    /** True while a non-calculator tool, rather than the evaluator, owns the shared display. */
    private boolean toolOwnsDisplay() {
        return mToolManager != null && mToolManager.isActive();
    }

    @NonNull
    @Override
    public Context getContext() {
        return this;
    }

    @Override
    public void setToolFormula(@NonNull CharSequence text) {
        Log.d("ToolDebug", "setToolFormula: [" + text + "] len=" + text.length());
        mFormulaText.changeTextTo(text);
    }

    @Override
    public void setToolResult(@NonNull CharSequence text) {
        Log.d("ToolDebug", "setToolResult: [" + text + "] len=" + text.length()
                + " resultTextSize(px)=" + mResultText.getTextSize());
        if (mIsOneLine && !panelOwnsDisplayRows()) {
            mResultText.setVisibility(View.VISIBLE);
        }
        mLastToolResult = text;
        final boolean wrapUppercaseResult = mUppercaseNumbers && text.length() > 0;
        applyUppercaseResultLayout(wrapUppercaseResult);
        mResultText.setText(new android.text.SpannableString(text), TextView.BufferType.SPANNABLE);
        mResultText.setLongClickable(text.length() > 0);
        mResultText.removeCallbacks(mFitUppercaseResult);
        if (wrapUppercaseResult) {
            mResultText.post(mFitUppercaseResult);
        }
    }

    @Override
    public void setToolFormulaTextSizeRangeSp(float maxSp, float minSp) {
        mFormulaText.setMaximumTextSizeOverride(
                TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, maxSp,
                        getResources().getDisplayMetrics()));
        mFormulaText.setMinimumTextSizeOverride(
                TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, minSp,
                        getResources().getDisplayMetrics()));
    }

    @Override
    public void setToolResultTextSizeSp(float sp) {
        Log.d("ToolDebug", "setToolResultTextSizeSp: " + sp + " (was " + mResultText.getTextSize() + "px)");
        mToolResultSp = sp;
        mResultText.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
    }

    @Override
    @Nullable
    public String getCurrentDisplayNumber() {
        String value = mResultText.getFullText(false /* withSeparators */);
        if (TextUtils.isEmpty(value)) {
            CharSequence formula = mFormulaText.getText();
            value = formula == null ? "" : formula.toString();
        }
        return extractNumber(value);
    }

    private RemainingKeypadLayout mRemainingKeypadLayout;
    private DateWindowLayout mDateWindowLayout;
    private FieldToolViewport mFieldToolViewport;
    private ConverterKeypadLayout mConverterKeypadLayout;
    private ProgrammerKeypadLayout mProgrammerKeypadLayout;
    private AdaptiveHistoryPane mHistoryPane;

    boolean isHistoryDocked(){return mHistoryPane!=null&&mHistoryPane.isWide();}

    void onHistoryDockChanged() {
        boolean docked=isHistoryDocked();
        mMainCalculator.setHistoryDocked(docked);
        View handle=findViewById(R.id.drag_handle_view);
        if(handle!=null)handle.setVisibility(docked?View.GONE:View.VISIBLE);
        androidx.appcompat.widget.Toolbar toolbar=findViewById(R.id.toolbar);
        toolbar.setNavigationIcon(docked?null:androidx.core.content.ContextCompat.getDrawable(this,R.drawable.ic_history));
        toolbar.setNavigationContentDescription(docked?null:getString(R.string.menu_history));
        mMainCalculator.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        HistoryFragment history=getHistoryFragment();
        if(history!=null)history.setDocked(docked);
        if(mHistoryPane!=null)mHistoryPane.placeHistoryView();
        invalidateOptionsMenu();
    }

    void ensureDockedHistory() {
        if(!isHistoryDocked())return;
        if(getHistoryFragment()==null)createHistoryFragment();
        mHistoryPane.placeHistoryView();
    }

    private void requestHistory() {
        if(isHistoryDocked()) {ensureDockedHistory();return;}
        mMainCalculator.transitionToEnd();
    }

    private void refreshHistory() {
        HistoryFragment history=getHistoryFragment();
        if(history!=null)history.refreshHistory();
    }

    boolean isMortgageViewport() {
        return mToolManager!=null&&mToolManager.getActive()!=null
            &&ToolId.MORTGAGE.equals(mToolManager.getActive().getId());
    }

    boolean wrapsFieldToolOutput() {
        return isMortgageViewport() || (mToolManager!=null&&mToolManager.getActive()!=null
            &&ToolId.TAX.equals(mToolManager.getActive().getId()));
    }

    private boolean usesFieldToolViewport() {
        if(mToolManager==null||mToolManager.getActive()==null)return false;
        String id=mToolManager.getActive().getId();
        return ToolId.BMI.equals(id)||ToolId.MORTGAGE.equals(id)||ToolId.TAX.equals(id);
    }

    /** These modes render all meaningful content inside tool_control_slot. */
    private boolean panelOwnsDisplayRows() {
        return mToolManager != null && mToolManager.getActive() != null
                && (ToolId.UNIT.equals(mToolManager.getActive().getId())
                || ToolId.CURRENCY.equals(mToolManager.getActive().getId())
                || ToolId.PROGRAMMER.equals(mToolManager.getActive().getId()));
    }

    @Override
    public void prepareForToolDisplay() {
        if(mFractionResult!=null)mFractionResult.clear();
        if(mConverterKeypadLayout!=null)mConverterKeypadLayout.setEnabled(false);
        if(mFieldToolViewport!=null)mFieldToolViewport.setEnabled(false);
        // CalculatorResult normally asks the evaluator to run again after every layout. Tool
        // setup changes its size and padding, so disable that request before touching the view;
        // otherwise a pending (not-yet-equals) calculator result can be redrawn over the tool.
        mResultText.setToolOutput(true);
        final boolean chainInput = mToolManager != null && mToolManager.getActive() != null
                && ToolId.RELATIONSHIP.equals(mToolManager.getActive().getId());
        // TextView promotes even SPANNABLE text to Editable when a TextWatcher is present.
        // The formula watcher is an INPUT auto-scroll hook; detach it for output roles.
        mFormulaText.removeTextChangedListener(mFormulaTextWatcher);
        if (chainInput) mFormulaText.addTextChangedListener(mFormulaTextWatcher);
        mFormulaText.setInputEnabled(chainInput);
        mResultText.setShouldEvaluateResult(CalculatorResult.SHOULD_NOT_EVALUATE, null);
        // Cancel optional and explicitly requested evaluations alike. Their asynchronous
        // callbacks are also ignored while toolOwnsDisplay() is true.
        mEvaluator.cancel(Evaluator.MAIN_INDEX, true);
        mResultText.clear();
        // Clear any leftover tool controls so the next tool owns the slot.
        if (mToolControlSlot != null) {
            mToolControlSlot.removeAllViews();
            mToolControlSlot.setVisibility(View.GONE);
        }
        // Cap the formula auto-size: labeled tool outputs (e.g. "年度税额 11,880") must not
        // grow to the tablet/foldable calculator max (128dip). Result line uses a compact
        // size so secondary numbers stay on one line.
        // Tools get the default tool range back unless they ask for a wider one (only the
        // kinship tool does, because its chain can grow much longer than a labeled result).
        mFormulaText.clearMinimumTextSizeOverride();
        mFormulaText.setMaximumTextSizeOverride(
                getResources().getDimension(R.dimen.tool_formula_max_textsize));
        final float toolResultPx = getResources().getDimension(R.dimen.tool_result_textsize);
        mResultText.setTextSize(TypedValue.COMPLEX_UNIT_PX, toolResultPx);
        mToolResultSp = pixelsToSp(toolResultPx);
        // Compact the formula/result paddings (the default has 32dp bottom for the calculator's
        // big result — that wastes space and causes field rows to push results out of view).
        final int fs = mFormulaText.getPaddingStart();
        mFormulaText.setPadding(fs, 2, mFormulaText.getPaddingEnd(), 1);
        final int rs = mResultText.getPaddingStart();
        mResultText.setPadding(rs, 1, mResultText.getPaddingEnd(), 2);
        // Reset any transforms/text the calculator applied so the tool owns the surface.
        restoreDisplayPositions();
        mFormulaText.changeTextTo("");
        // Empty text is not enough: these selectable shared views still own an Editor and
        // can draw a caret below the converter. Do not disable touch/selection globally.
        final int sharedVisibility = panelOwnsDisplayRows() ? View.GONE : View.VISIBLE;
        findViewById(R.id.shared_display_rows).setVisibility(sharedVisibility);
        mFormulaContainer.setVisibility(sharedVisibility);
        mFormulaText.setVisibility(sharedVisibility);
        mResultText.setVisibility(sharedVisibility);
        if(mToolManager!=null && mToolManager.getActive()!=null
                && ToolId.DATE.equals(mToolManager.getActive().getId())) {
            if(mDateWindowLayout==null)mDateWindowLayout=new DateWindowLayout(this);
            mDateWindowLayout.setEnabled(true);
        }
        if(usesFieldToolViewport()) {
            if(mFieldToolViewport==null)mFieldToolViewport=new FieldToolViewport(this);
            mFieldToolViewport.setEnabled(true);
        }
        if(mToolManager!=null && mToolManager.getActive()!=null
                && (ToolId.UNIT.equals(mToolManager.getActive().getId())
                || ToolId.CURRENCY.equals(mToolManager.getActive().getId()))) {
            if(mConverterKeypadLayout==null)mConverterKeypadLayout=new ConverterKeypadLayout(this);
            mConverterKeypadLayout.setEnabled(true);
        }
    }

    @Override
    public void restoreCalculatorDisplay() {
        if(mDateWindowLayout!=null)mDateWindowLayout.setEnabled(false);
        if(mConverterKeypadLayout!=null)mConverterKeypadLayout.setEnabled(false);
        if(mFieldToolViewport!=null)mFieldToolViewport.setEnabled(false);
        mFormulaText.removeTextChangedListener(mFormulaTextWatcher);
        mFormulaText.addTextChangedListener(mFormulaTextWatcher);
        mFormulaText.setInputEnabled(true);
        mResultText.setToolOutput(false);
        findViewById(R.id.shared_display_rows).setVisibility(View.VISIBLE);
        // Restore explicitly even when setState(INPUT) is a no-op (already in INPUT).
        mFormulaContainer.setVisibility(View.VISIBLE);
        mFormulaText.setVisibility(View.VISIBLE);
        mResultText.setVisibility(mIsOneLine ? View.INVISIBLE : View.VISIBLE);
        // Reclaim the display for the calculator and re-drive it from the evaluator.
        if (mToolControlSlot != null) {
            mToolControlSlot.removeAllViews();
            mToolControlSlot.setVisibility(View.GONE);
        }
        mResultText.setTextSize(TypedValue.COMPLEX_UNIT_PX, mResultTextSizeOriginalPx);
        mToolResultSp = 0f;
        mLastToolResult = null;
        applyUppercaseResultLayout(false);
        updateUppercaseToggle();
        mFormulaText.clearMaximumTextSizeOverride();
        mFormulaText.clearMinimumTextSizeOverride();
        // Restore the original formula/result paddings.
        mFormulaText.setPadding(mFormulaText.getPaddingStart(), mFormulaPadTop,
                mFormulaText.getPaddingEnd(), mFormulaPadBottom);
        mResultText.setPadding(mResultText.getPaddingStart(), mResultPadTop,
                mResultText.getPaddingEnd(), mResultPadBottom);
        restoreDisplayPositions();
        redisplayFormula();
        setState(CalculatorState.INPUT);
        mResultText.setShouldEvaluateResult(CalculatorResult.SHOULD_EVALUATE, this);
        evaluateInstantIfNecessary();
        updateScientificToggleVisibility();
    }

    @Override
    @Nullable
    public ViewGroup getToolControlSlot() {
        return mToolControlSlot;
    }

    @Override
    public boolean isScientificPadVisible() {
        final View advanced = findViewById(R.id.advanced_pad);
        return advanced != null && advanced.getVisibility() == View.VISIBLE;
    }

    @Override
    public void setExpandedDisplay(boolean expanded) {
        if(mFractionResult!=null)mFractionResult.clear();
        if(mRemainingKeypadLayout!=null)mRemainingKeypadLayout.setEnabled(false,false);
        if(mDateWindowLayout!=null)mDateWindowLayout.setEnabled(false);
        // Input-heavy tools want more display room: hide the scientific pad. The layout grows
        // the display automatically when it is gone. In calculator mode the user's toggle wins.
        applyAdvancedPadVisibility(expanded ? false : mScientificVisible);
        updateScientificToggleVisibility();
    }

    @Override
    public void refreshOptionsMenu() {
        invalidateOptionsMenu();
        // The active tool has (re)mounted: refresh the corner indicator and, when 大写 is on,
        // hand the setting to the tool that just became active.
        updateUppercaseToggle();
        if (mUppercaseNumbers) {
            applyUppercaseNumbers();
        }
    }

    @Override
    public void setProgrammerPadMode(boolean enabled, int radix) {
        if(!enabled && mProgrammerKeypadLayout!=null)mProgrammerKeypadLayout.setEnabled(false);
        // Programmer keys A-F and bitwise operators live in this pad, so force it visible while
        // the mode is active and restore the user's scientific-pad preference afterward.
        applyAdvancedPadVisibility(enabled || mScientificVisible);
        final int[] programmerIds = {
                R.id.op_sqrt, R.id.const_pi, R.id.op_pow, R.id.op_fact,
                R.id.toggle_mode, R.id.fun_sin, R.id.fun_cos, R.id.fun_tan,
                R.id.toggle_inv, R.id.const_e, R.id.fun_ln, R.id.fun_log
        };
        final int[] programmerLabels = {
                R.string.programmer_key_a, R.string.programmer_key_b,
                R.string.programmer_key_c, R.string.programmer_key_d,
                R.string.programmer_key_e, R.string.programmer_key_f,
                R.string.programmer_and, R.string.programmer_or,
                R.string.programmer_xor, R.string.programmer_not,
                R.string.programmer_shift_left, R.string.programmer_shift_right
        };

        if (enabled) {
            for (View inverse : mInverseButtons) {
                inverse.setVisibility(View.GONE);
            }
            for (int i = 0; i < programmerIds.length; i++) {
                final TextView key = findViewById(programmerIds[i]);
                key.setVisibility(View.VISIBLE);
                key.setText(programmerLabels[i]);
                key.setContentDescription(getString(programmerLabels[i]));
                // A-F are valid only in hexadecimal; bitwise keys are always available.
                key.setEnabled(i >= 6 || radix == 16);
            }
            // Visible text only: a content description duplicating it would double TalkBack's
            // reading and clash with the mode-pill segment's description in UI tests.
            mModeView.setText(R.string.tool_programmer);
        } else {
            restoreScientificPadLabels();
            onModeChanged(mEvaluator.getDegreeMode(Evaluator.MAIN_INDEX));
            onInverseToggled(mInverseToggle.isSelected());
        }

        final int[] digitIds = {
                R.id.digit_0, R.id.digit_1, R.id.digit_2, R.id.digit_3, R.id.digit_4,
                R.id.digit_5, R.id.digit_6, R.id.digit_7, R.id.digit_8, R.id.digit_9
        };
        for (int digit = 0; digit < digitIds.length; digit++) {
            findViewById(digitIds[digit]).setEnabled(!enabled || digit < radix);
        }
        findViewById(R.id.dec_point).setEnabled(!enabled);
        if(enabled) {
            if(mProgrammerKeypadLayout==null)mProgrammerKeypadLayout=new ProgrammerKeypadLayout(this);
            mProgrammerKeypadLayout.setEnabled(true);
        }
    }

    private void restoreScientificPadLabels() {
        findViewById(R.id.toggle_mode).setEnabled(true);
        setPadLabel(R.id.op_sqrt, R.string.op_sqrt, R.string.desc_op_sqrt);
        setPadLabel(R.id.const_pi, R.string.const_pi, R.string.desc_const_pi);
        setPadLabel(R.id.op_pow, R.string.op_pow, R.string.desc_op_pow);
        setPadLabel(R.id.op_fact, R.string.op_fact, R.string.desc_op_fact);
        setPadLabel(R.id.fun_sin, R.string.fun_sin, R.string.desc_fun_sin);
        setPadLabel(R.id.fun_cos, R.string.fun_cos, R.string.desc_fun_cos);
        setPadLabel(R.id.fun_tan, R.string.fun_tan, R.string.desc_fun_tan);
        setPadLabel(R.id.toggle_inv, R.string.inv, R.string.desc_inv_off);
        setPadLabel(R.id.const_e, R.string.const_e, R.string.desc_const_e);
        setPadLabel(R.id.fun_ln, R.string.fun_ln, R.string.desc_fun_ln);
        setPadLabel(R.id.fun_log, R.string.fun_log, R.string.desc_fun_log);
    }

    private void setPadLabel(int viewId, int textRes, int descriptionRes) {
        final TextView key = findViewById(viewId);
        key.setText(textRes);
        key.setContentDescription(getString(descriptionRes));
        key.setEnabled(true);
    }

    @Override
    public void setRelationshipPadMode(boolean enabled, boolean reverse) {
        if (enabled) {
            // Every numeric/operator key becomes a relationship noun; the labels come from the
            // same map the mode uses to interpret the presses, so they can never disagree.
            for (Map.Entry<Integer, RelationshipCalculator.Key> entry
                    : RelationshipMode.padMapping().entrySet()) {
                final TextView key = findViewById(entry.getKey());
                final RelationshipCalculator.Key relative = entry.getValue();
                key.setText(relative.label);
                key.setContentDescription(relative.description);
                key.setEnabled(true);
            }
            // 互查 reuses the unit converter's swap icon: two characters never fit a pad key,
            // and the icon reads as "swap the direction of the question" in any language.
            final HapticButton swap = findViewById(R.id.dec_point);
            swap.setText("");
            swap.setIconResource(R.drawable.ic_unit_swap);
            swap.setIconTint(null);
            swap.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
            swap.setIconSize(getResources().getDimensionPixelSize(R.dimen.button_iconsize));
            swap.setIconPadding(0);
            swap.setContentDescription(getString(R.string.desc_relationship_reverse));
            swap.setEnabled(true);
            // Flip the arrows while 互查 is on; the formula line spells the state out anyway.
            swap.setRotation(reverse ? 180f : 0f);
            swap.setCheckable(true);
            swap.setChecked(reverse);
            swap.setSelected(reverse);
            // Visible text only; the pill segment owns the tool's content description.
            mModeView.setText(R.string.tool_relationship);
        } else {
            restoreNumericPadLabels();
            onModeChanged(mEvaluator.getDegreeMode(Evaluator.MAIN_INDEX));
        }
    }

    private void restoreNumericPadLabels() {
        setPadLabel(R.id.paren, R.string.paren, R.string.desc_paren);
        setPadLabel(R.id.op_pct, R.string.op_pct, R.string.desc_op_pct);
        setPadLabel(R.id.op_div, R.string.op_div, R.string.desc_op_div);
        setPadLabel(R.id.op_mul, R.string.op_mul, R.string.desc_op_mul);
        setPadLabel(R.id.op_sub, R.string.op_sub, R.string.desc_op_sub);
        setPadLabel(R.id.op_add, R.string.op_add, R.string.desc_op_add);
        final int[] digitIds = {
                R.id.digit_0, R.id.digit_1, R.id.digit_2, R.id.digit_3, R.id.digit_4,
                R.id.digit_5, R.id.digit_6, R.id.digit_7, R.id.digit_8, R.id.digit_9
        };
        final int[] digitLabels = {
                R.string.digit_0, R.string.digit_1, R.string.digit_2, R.string.digit_3,
                R.string.digit_4, R.string.digit_5, R.string.digit_6, R.string.digit_7,
                R.string.digit_8, R.string.digit_9
        };
        for (int i = 0; i < digitIds.length; i++) {
            final TextView key = findViewById(digitIds[i]);
            key.setText(digitLabels[i]);
            key.setContentDescription(getString(digitLabels[i]));
            key.setEnabled(true);
        }
        final HapticButton swap = findViewById(R.id.dec_point);
        swap.setRotation(0f);
        swap.setIcon(null);
        swap.setIconTint(null);
        swap.setText(getDecimalSeparator());
        swap.setContentDescription(getString(R.string.desc_dec_point));
        swap.setEnabled(true);
        swap.setCheckable(false);
        swap.setChecked(false);
        swap.setSelected(false);
    }

    /**
     * Refreshes the segmented control. All four core segments stay visible in every mode (a mode
     * switcher that hides its own entries strands the user); only their enabled state changes,
     * and tools that own the display leave no core segment selected.
     */
    private void updateScientificToggleVisibility() {
        if (mModeBar == null) {
            return;
        }
        final ToolMode active = mToolManager == null ? null : mToolManager.getActive();
        final String activeId = active == null ? null : active.getId();
        final boolean isCalculator = activeId == null || ToolId.CALCULATOR.equals(activeId);
        final boolean isUnit = ToolId.UNIT.equals(activeId);
        final boolean isCurrency = ToolId.CURRENCY.equals(activeId);
        if (mSegmentBasicView != null) {
            mSegmentBasicView.setEnabled(true);
        }
        if (mSegmentScientificView != null) {
            // An enabled mode entry also lets the framework show its long-press name.
            // The existing click handler safely leaves a tool before opening science mode.
            mSegmentScientificView.setEnabled(true);
        }
        if (mSegmentUnitView != null) {
            mSegmentUnitView.setEnabled(true);
        }
        if (mSegmentCurrencyView != null) {
            mSegmentCurrencyView.setEnabled(true);
        }
        mModeBar.setModeSelection(isCalculator && !mScientificVisible,
                isCalculator && mScientificVisible, isUnit, isCurrency);
        boolean remaining=isCalculator||ToolId.RELATIONSHIP.equals(activeId);
        if(remaining&&mRemainingKeypadLayout==null)mRemainingKeypadLayout=new RemainingKeypadLayout(this);
        if(mRemainingKeypadLayout!=null)mRemainingKeypadLayout.setEnabled(remaining,isCalculator&&mScientificVisible);
    }

    // ==== Chinese uppercase numerals (中文大写数字) ====

    private void setupUppercaseToggle() {
        mUppercaseToggle = findViewById(R.id.uppercase_toggle);
        mUppercaseToggle.setOnClickListener(view -> {
            mUppercaseNumbers = !mUppercaseNumbers;
            applyUppercaseNumbers();
        });
        updateUppercaseToggle();
    }

    /** Push the current 大写 setting to the active tool and refresh the corner indicator. */
    private void applyUppercaseNumbers() {
        final ToolMode active = mToolManager == null ? null : mToolManager.getActive();
        if (active != null && active.supportsUppercaseNumbers()) {
            active.setUppercaseNumbers(mUppercaseNumbers);
        }
        if (!mUppercaseNumbers) {
            // Back to digits: single line again, at the size the tool asked for (the 大写
            // output may have shrunk it to fit a long amount).
            applyUppercaseResultLayout(false);
            mResultText.setTextSize(TypedValue.COMPLEX_UNIT_SP,
                    mToolResultSp > 0f ? mToolResultSp : DEFAULT_TOOL_RESULT_SP);
        }
        updateUppercaseToggle();
    }

    /**
     * Show the 大写 toggle in the top-left corner while a tool that reports
     * {@link ToolMode#supportsUppercaseNumbers()} is active, and restore the DEG/RAD indicator
     * otherwise (the indicator is meaningless next to a loan or a tax figure).
     */
    private void updateUppercaseToggle() {
        if (mUppercaseToggle == null) {
            return;
        }
        final ToolMode active = mToolManager == null ? null : mToolManager.getActive();
        final boolean supported = active != null && active.supportsUppercaseNumbers();
        mUppercaseToggle.setVisibility(supported ? View.VISIBLE : View.GONE);
        mUppercaseToggle.setSelected(mUppercaseNumbers);
        // Preview the conversion itself: familiar Arabic 1 while off, financial 壹 while on.
        mUppercaseToggle.setText(mUppercaseNumbers
                ? R.string.tool_uppercase_toggle_on : R.string.tool_uppercase_toggle);
        // Use an explicit high-contrast inactive color. Resolving textColorSecondary as a raw
        // TypedValue can produce a resource id rather than a color, making the off icon vanish.
        final int inactiveColor = ContextCompat.getColor(
                this, R.color.display_formula_text_color);
        mUppercaseToggle.setTextColor(mUppercaseNumbers
                ? MaterialColors.getColor(
                        mUppercaseToggle, android.R.attr.colorPrimary, inactiveColor)
                : inactiveColor);
        mUppercaseToggle.setContentDescription(getString(mUppercaseNumbers
                ? R.string.desc_uppercase_numbers_on : R.string.desc_uppercase_numbers_off));
        if (supported) {
            mModeView.setVisibility(View.GONE);
            mModeViewHidden = true;
        } else if (mModeViewHidden) {
            mModeViewHidden = false;
            mModeView.setVisibility(View.VISIBLE);
            // Programmer / kinship write their own label into this slot, so only the
            // calculator's DEG/RAD indicator is restored here.
            if (active == null || ToolId.CALCULATOR.equals(active.getId())) {
                onModeChanged(mEvaluator.getDegreeMode(Evaluator.MAIN_INDEX));
            }
        }
    }

    /**
     * A 大写 amount is several times longer than its digits, so the result line wraps onto as
     * many lines as it needs (up to {@link #UPPERCASE_MAX_LINES}) instead of being cut off;
     * the height follows the content rather than sharing the display with the formula line.
     */
    private void applyUppercaseResultLayout(boolean enabled) {
        final ViewGroup.LayoutParams params = mResultText.getLayoutParams();
        if (enabled || wrapsFieldToolOutput()) {
            mResultText.setSingleLine(false);
            mResultText.setMaxLines(wrapsFieldToolOutput()?Integer.MAX_VALUE:UPPERCASE_MAX_LINES);
            mResultText.setHorizontallyScrolling(false);
            mResultText.setEllipsize(null);
            mResultText.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
            mResultText.setGravity(Gravity.BOTTOM | Gravity.START);
            if (params instanceof LinearLayout.LayoutParams) {
                // Portrait: let the result take the height it needs instead of sharing the
                // display with the (short) formula line.
                final LinearLayout.LayoutParams linear = (LinearLayout.LayoutParams) params;
                linear.height = LinearLayout.LayoutParams.WRAP_CONTENT;
                linear.weight = 0f;
            }
        } else {
            mResultText.setSingleLine(true);
            mResultText.setMaxLines(1);
            mResultText.setHorizontallyScrolling(true);
            mResultText.setEllipsize(null);
            mResultText.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_END);
            mResultText.setGravity(Gravity.BOTTOM | Gravity.END);
            if (params instanceof LinearLayout.LayoutParams) {
                final LinearLayout.LayoutParams linear = (LinearLayout.LayoutParams) params;
                linear.height = usesFieldToolViewport() ? LinearLayout.LayoutParams.WRAP_CONTENT : 0;
                linear.weight = usesFieldToolViewport() ? 0f : 1f;
            }
        }
        mResultText.setLayoutParams(params);
    }

    /** Shrink the 大写 result (down to its minimum size) until it fits without truncation. */
    private void fitUppercaseResult() {
        if (!mUppercaseNumbers || mLastToolResult == null) {
            return;
        }
        mResultText.removeCallbacks(mFitUppercaseResult);
        final int available = mResultText.getWidth()
                - mResultText.getPaddingLeft() - mResultText.getPaddingRight();
        if (available <= 0) {
            // Not laid out yet (first render of the tool): try again after the next pass.
            mResultText.post(mFitUppercaseResult);
            return;
        }
        final float maxSp = pixelsToSp(
                getResources().getDimension(R.dimen.tool_uppercase_result_textsize));
        final float minSp = pixelsToSp(
                getResources().getDimension(R.dimen.tool_uppercase_result_min_textsize));
        // Always start from the largest size so a shorter amount grows back after a long one.
        float sp = maxSp;
        final TextPaint paint = mResultText.getPaint();
        while (sp > minSp) {
            paint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp,
                    getResources().getDisplayMetrics()));
            // Chinese breaks between any two characters, so the line count follows from width.
            final int lines = (int) Math.max(1, Math.ceil(
                    Layout.getDesiredWidth(mLastToolResult, paint) / available));
            if (lines <= UPPERCASE_MAX_LINES) {
                break;
            }
            sp -= 1f;
        }
        mResultText.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
    }

    private float pixelsToSp(float px) {
        return px / getResources().getDisplayMetrics().scaledDensity;
    }

    private void setupScientificToggle() {
        mModeBar = findViewById(R.id.tool_bar);
        mSegmentBasicView = findViewById(R.id.mode_segment_basic);
        mSegmentScientificView = findViewById(R.id.mode_segment_scientific);
        mSegmentUnitView = findViewById(R.id.mode_segment_unit);
        mSegmentCurrencyView = findViewById(R.id.mode_segment_currency);
        // Keep the first-run calculator focused on the standard keypad. The scientific pad is
        // still one tap away and the user's previous visibility choice remains persisted.
        mScientificVisible = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .getBoolean(PREF_SCIENTIFIC, false);
        applyAdvancedPadVisibility(mScientificVisible);
        updateScientificToggleVisibility();
    }

    /**
     * {@code android:onClick} handler for the four core segments:
     * 123 returns to the calculator (restoring the persisted fx state) and, when already there,
     * selects the standard keypad; fx toggles the scientific pad; the units / currency segments
     * open their converter directly.
     */
    public void onModeSegmentClick(View v) {
        final int id = v.getId();
        if (id == R.id.mode_segment_basic) {
            final boolean leavingTool = mToolManager != null && mToolManager.isActive();
            if (leavingTool) {
                // Returning from a tool restores the persisted fx preference: activating the
                // calculator already re-applies it through setExpandedDisplay(false).
                mToolManager.activate(ToolId.CALCULATOR);
            } else {
                // Already in the calculator: 123 is the standard keypad, so fx goes off.
                setScientificPadVisible(false, /* persist */ true);
            }
        } else if (id == R.id.mode_segment_scientific) {
            final boolean leavingTool = mToolManager != null && mToolManager.isActive();
            if (leavingTool) {
                mToolManager.activate(ToolId.CALCULATOR);
            }
            setScientificPadVisible(leavingTool || !mScientificVisible, /* persist */ true);
        } else if (id == R.id.mode_segment_unit) {
            if (mToolManager != null) {
                mToolManager.activate(ToolId.UNIT);
            }
        } else if (id == R.id.mode_segment_currency) {
            if (mToolManager != null) {
                mToolManager.activate(ToolId.CURRENCY);
            }
        }
    }

    /**
     * Shows or hides the scientific pad, remembering the choice, and keeps the mode strip in
     * sync. Tools that need the whole display (fields, date, kinship) opt out through
     * {@link #setExpandedDisplay(boolean)}.
     */
    private void setScientificPadVisible(boolean visible, boolean persist) {
        if(mFractionResult!=null)mFractionResult.clear();
        if(mRemainingKeypadLayout!=null)mRemainingKeypadLayout.setEnabled(false,false);
        mScientificVisible = visible;
        if (persist) {
            getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                    .edit().putBoolean(PREF_SCIENTIFIC, visible).apply();
        }
        boolean forceExpanded = false;
        if (mToolManager != null && mToolManager.isActive()) {
            ToolMode active = mToolManager.getActive();
            if (active != null && active.wantsExpandedDisplay()) {
                forceExpanded = true;
            }
        }
        if (!forceExpanded) {
            applyAdvancedPadVisibility(visible);
        }
        updateScientificToggleVisibility();
        refreshFractionResult();
    }

    /**
     * Shows or hides the scientific pad. The pad block (@id/pad_stack) keeps its height, so the
     * 123 / fx / units / currency strip and the display above it do not move: hiding the pad
     * simply hands its
     * rows to the digit pad, which is what Google Calculator v10 does (5 tall rows on the standard
     * keypad, 3 flat scientific rows plus 5 shorter digit rows when fx is on).
     */
    private void applyAdvancedPadVisibility(boolean visible) {
        final View advanced = findViewById(R.id.advanced_pad);
        final View input = findViewById(R.id.input_pad);
        if (advanced != null) {
            advanced.setVisibility(visible ? View.VISIBLE : View.GONE);
        }
        if (input != null) {
            final ViewGroup.LayoutParams lp = input.getLayoutParams();
            // Portrait only: the pads are stacked vertically there and share the block height, so
            // hiding the scientific pad gives its rows to the digit pad. In landscape they sit
            // side by side in a horizontal chain and keep separate fills.
            if (lp instanceof LinearLayout.LayoutParams
                    && input.getParent() instanceof LinearLayout
                    && ((LinearLayout) input.getParent()).getOrientation() == LinearLayout.VERTICAL
                    && ((LinearLayout.LayoutParams) lp).weight > 0) {
                final LinearLayout.LayoutParams weight = (LinearLayout.LayoutParams) lp;
                weight.weight = getResources().getInteger(visible
                        ? R.integer.input_pad_weight : R.integer.scientific_off_input_pad_weight);
                input.setLayoutParams(weight);
            }
        }
        if (mMainCalculator != null) {
            // Both orientations put the pads inside pad_stack. A visibility-only constraint
            // for advanced_pad in MotionLayout creates an independent, positionless state;
            // the panel can then jump to (0,0). Move the stack via the scene and let its
            // LinearLayout lay out visible children instead of adding child constraints here.
            mMainCalculator.requestLayout();
            mMainCalculator.post(() -> mMainCalculator.requestLayout());
        }
    }

    /**
     * Tolerantly extract a decimal number from the displayed text, handling digit-grouping
     * separators and the calculator's special minus sign. Returns null if none is found.
     * Used to carry a value from the calculator into a newly activated tool.
     */
    @Nullable
    private String extractNumber(String text) {
        if (text == null) {
            return null;
        }
        String cleaned = text.replace(KeyMaps.translateResult(","), "");
        cleaned = cleaned.replace(String.valueOf(KeyMaps.MINUS_SIGN), "-").trim();
        if (cleaned.isEmpty()) {
            return null;
        }
        try {
            new BigDecimal(cleaned);
            return cleaned;
        } catch (NumberFormatException ignored) {
            // Fall through: try to peel off a leading numeric token.
        }
        int start = 0;
        if (start < cleaned.length()
                && (cleaned.charAt(0) == '-' || cleaned.charAt(0) == '+')) {
            start = 1;
        }
        int end = start;
        boolean seenDigit = false;
        boolean seenDot = false;
        while (end < cleaned.length()) {
            char c = cleaned.charAt(end);
            if (Character.isDigit(c)) {
                seenDigit = true;
                end++;
            } else if (c == '.' && !seenDot) {
                seenDot = true;
                end++;
            } else {
                break;
            }
        }
        if (seenDigit && end > start) {
            String token = cleaned.substring(0, end);
            try {
                new BigDecimal(token);
                return token;
            } catch (NumberFormatException ignored) {
            }
        }
        return null;
    }

    public interface OnDisplayMemoryOperationsListener {
        boolean shouldDisplayMemory();
    }

    private void setupEdgeToEdge() {
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        // Paint the actual regions behind system icons, including a two-colour tablet status
        // bar. Content remains inset; no fixed bar heights and no progress-dependent padding.
        android.view.WindowManager.LayoutParams attributes=getWindow().getAttributes();
        attributes.layoutInDisplayCutoutMode=android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        getWindow().setAttributes(attributes);
        getWindow().setStatusBarColor(android.graphics.Color.TRANSPARENT);
        getWindow().setNavigationBarColor(android.graphics.Color.TRANSPARENT);
        getWindow().setStatusBarContrastEnforced(false);
        getWindow().setNavigationBarContrastEnforced(false);
        ViewCompat.setOnApplyWindowInsetsListener(requireViewById(R.id.main_calculator),
            (v, windowInsets) -> {
                Insets insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars()
                        | WindowInsetsCompat.Type.displayCutout());
                v.setPadding(0, insets.top, 0, insets.bottom);
                if(mHistoryPane!=null)mHistoryPane.scheduleFit();
                return WindowInsetsCompat.CONSUMED;
            });
    }
}
