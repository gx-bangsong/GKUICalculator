/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.calculator2.tools.modes;

import android.content.Context;
import android.os.Bundle;
import com.android.calculator2.tools.ToolState;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.ImageButton;
import android.widget.TextView;
import android.widget.EditText;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.PopupMenu;

import com.android.calculator2.R;
import com.android.calculator2.tools.ToolHost;
import com.android.calculator2.tools.ToolId;
import com.android.calculator2.tools.ToolMode;
import com.android.calculator2.tools.data.UnitCategory;
import com.android.calculator2.tools.data.UnitDef;
import com.android.calculator2.tools.data.UnitRepository;
import com.android.calculator2.tools.model.DecimalExpression;
import com.android.calculator2.tools.model.DecimalExpression.Operation;
import com.android.calculator2.tools.model.TemperatureConversion;
import com.android.calculator2.tools.model.UnitConversion;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.MaterialAutoCompleteTextView;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Offline, data-driven unit conversion. Categories remain as inline, horizontally scrollable pills;
 * individual unit menus are anchored to their current selectors. Linear categories also expose an
 * "Add custom unit" action that persists an exact conversion factor through {@link UnitRepository}.
 */
public class UnitConverterMode implements ToolMode {

    private static final MathContext MC = new MathContext(15, RoundingMode.HALF_UP);
    private static final MathContext DISPLAY_MC = new MathContext(12, RoundingMode.HALF_UP);
    private static final String DEFAULT_INPUT = "1";
    private static final String PREFS_NAME = "calc_tools";
    private static final String PREF_SECONDARY = "unit_secondary_output";
    private static final int SELECTOR_FROM = 0;
    private static final int SELECTOR_TO = 1;
    private static final int SELECTOR_TO_SECONDARY = 2;

    @Nullable
    private UnitRepository mRepository;
    @NonNull
    private List<UnitCategory> mCategories = Collections.emptyList();

    private int mCategoryIndex;
    private int mFromIndex;
    private int mToIndex;
    private int mToSecondaryIndex;
    private boolean mSecondaryEnabled;

    private int mCaret = -1;

    private final DecimalExpression mInput = new DecimalExpression(DEFAULT_INPUT);

    @Nullable
    private ToolHost mHost;
    @Nullable
    private View mControlRoot;
    @Nullable
    private ChipGroup mCategoryPills;
    @Nullable
    private TextView mFromView;
    @Nullable
    private TextView mToView;
    @Nullable
    private TextView mInputView;
    @Nullable
    private TextView mResultView;
    @Nullable
    private View mSecondaryRow;
    @Nullable
    private TextView mToSecondaryView;
    @Nullable
    private TextView mSecondaryResultView;
    @Nullable
    private PopupMenu mOpenDropdown;

    @NonNull
    @Override
    public String getId() {
        return ToolId.UNIT;
    }

    @Override
    public int getNameRes() {
        return R.string.tool_unit;
    }

    @Override
    public int getIconRes() {
        // The units core segment is declared in tool_bar.xml and reuses the converter swap glyph
        // (ic_unit_swap), the same drawable the result rows use; there is no second copy.
        return R.drawable.ic_unit_swap;
    }

    @Override
    public boolean wantsExpandedDisplay() {
        // The category pills plus the two conversion rows need the whole display, with or without
        // the optional second output. The scientific pad is hidden while this tool is active and
        // restored when the user returns to the calculator.
        return true;
    }

    @Override
    public boolean supportsSecondaryOutput() {
        return true;
    }

    @Override
    public boolean isSecondaryOutputEnabled() {
        return mSecondaryEnabled;
    }

    @Override
    public void setSecondaryOutputEnabled(boolean enabled) {
        mSecondaryEnabled = enabled;
        if (mHost != null) {
            mHost.getContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit().putBoolean(PREF_SECONDARY, enabled).apply();
        }
        updateSecondaryVisibility();
        redisplay();
    }

    @Override public Bundle saveState() {
        Bundle state=new Bundle();state.putStringArray("input",mInput.saveEditingState());
        state.putInt("from",mFromIndex);state.putInt("to",mToIndex);state.putInt("secondary",mToSecondaryIndex);
        state.putBoolean("secondaryEnabled",mSecondaryEnabled);
        state.putBundle("selection",ToolState.selection(mInputView));
        state.putInt("category",mCategoryIndex);
        return state;
    }
    @Override public void onRestore(ToolHost host,Bundle state) { activate(host,null,state); }
    @Override public void onActivate(ToolHost host,String carryValue) { activate(host,carryValue,null); }
    private void activate(ToolHost host,String carryValue,Bundle state) {
        mHost = host;
        final Context context = host.getContext();
        if (mRepository == null) {
            mRepository = new UnitRepository(context);
        }
        mCategories = mRepository.getCategories();

        if(state==null) {
        mCaret = -1;
        mInput.set(carryValue != null ? carryValue : DEFAULT_INPUT);
        mCategoryIndex = 0;
        mFromIndex = 0;
        mToIndex = Math.min(1, Math.max(0, currentUnitCount() - 1));
        mToSecondaryIndex = Math.min(2, Math.max(0, currentUnitCount() - 1));
        mSecondaryEnabled = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(PREF_SECONDARY, false);
        } else {
            mCaret=-1;mInput.restoreEditingState(state.getStringArray("input"));
            mCategoryIndex=state.getInt("category");mFromIndex=state.getInt("from");
            mToIndex=state.getInt("to");mToSecondaryIndex=state.getInt("secondary");
            mSecondaryEnabled=state.getBoolean("secondaryEnabled");
        }

        mountControls(context);
        redisplay();
        if(state!=null) ToolState.restoreSelection(mInputView,state.getBundle("selection"));
    }

    @Override
    public void onDeactivate(@NonNull ToolHost host) {
        unmountControls(host);
        mHost = null;
    }

    @Override
    public boolean onPadKey(int viewId) {
        Operation operation;
        if (viewId == R.id.op_add) operation = Operation.ADD;
        else if (viewId == R.id.op_sub) operation = Operation.SUBTRACT;
        else if (viewId == R.id.op_mul) operation = Operation.MULTIPLY;
        else if (viewId == R.id.op_div) operation = Operation.DIVIDE;
        else if (viewId == R.id.eq) {
            mInput.onEquals();
            mCaret = mInput.getDisplayText().length();
            redisplay();
            return true;
        } else return false;
        int edited = mInput.insertOperator(operation, selectionStart(), selectionEnd());
        if (edited < 0) return true;
        mCaret = edited;
        redisplay();
        return true;
    }

    @Override
    public void onDigit(int digit) {
        mCaret = mInput.insertDigit(digit, selectionStart(), selectionEnd());
        redisplay();
    }

    @Override
    public void onDecimalPoint() {
        mCaret = mInput.insertDecimalPoint(selectionStart(), selectionEnd());
        redisplay();
    }

    @Override
    public void onDelete() {
        mCaret = mInput.deleteAt(selectionStart(), selectionEnd());
        redisplay();
    }

    @Override
    public void onClear() {
        mInput.onClear();
        mCaret = 0;
        redisplay();
    }

    private int selectionStart() {
        if (mInputView == null || mInputView.getSelectionStart() < 0) {
            return mInput.getDisplayText().length();
        }
        return Math.min(mInputView.getSelectionStart(), mInputView.getSelectionEnd());
    }

    private int selectionEnd() {
        if (mInputView == null || mInputView.getSelectionEnd() < 0) {
            return mInput.getDisplayText().length();
        }
        return Math.max(mInputView.getSelectionStart(), mInputView.getSelectionEnd());
    }

    // ---- UI ----

    private void mountControls(@NonNull Context context) {
        final ToolHost host = mHost;
        if (host == null) {
            return;
        }
        final ViewGroup slot = host.getToolControlSlot();
        if (slot == null) {
            return;
        }
        mControlRoot = LayoutInflater.from(context)
                .inflate(R.layout.tool_unit_control, slot, false);
        mCategoryPills = mControlRoot.findViewById(R.id.unit_category_pills);
        mFromView = mControlRoot.findViewById(R.id.unit_from);
        mToView = mControlRoot.findViewById(R.id.unit_to);
        mInputView = mControlRoot.findViewById(R.id.unit_input_text);
        mResultView = mControlRoot.findViewById(R.id.unit_result_text);
        mSecondaryRow = mControlRoot.findViewById(R.id.unit_secondary_row);
        mToSecondaryView = mControlRoot.findViewById(R.id.unit_to_2);
        mSecondaryResultView = mControlRoot.findViewById(R.id.unit_result_2_text);
        // Only the source is editable. Outputs are selectable TextViews, not editors.
        if (mInputView != null) mInputView.setShowSoftInputOnFocus(false);

        final ImageButton swap = mControlRoot.findViewById(R.id.unit_swap);
        swap.setOnClickListener(v -> swapUnits());

        configureCategoryPills(context);
        configureUnitDropdowns();
        updateLabels();
        updateSecondaryVisibility();

        slot.removeAllViews();
        slot.addView(mControlRoot);
        slot.setVisibility(View.VISIBLE);
    }

    private void unmountControls(@NonNull ToolHost host) {
        if (mOpenDropdown != null) {
            mOpenDropdown.dismiss();
            mOpenDropdown = null;
        }
        final ViewGroup slot = host.getToolControlSlot();
        if (slot != null) {
            slot.removeAllViews();
            slot.setVisibility(View.GONE);
        }
        mControlRoot = null;
        mCategoryPills = null;
        mFromView = null;
        mToView = null;
        mInputView = null;
        mResultView = null;
        mSecondaryRow = null;
        mToSecondaryView = null;
        mSecondaryResultView = null;
    }

    private void configureCategoryPills(@NonNull Context context) {
        if (mCategoryPills == null) {
            return;
        }
        mCategoryPills.setSingleSelection(true);
        mCategoryPills.setSelectionRequired(true);
        mCategoryPills.removeAllViews();
        for (int i = 0; i < mCategories.size(); i++) {
            final int categoryIndex = i;
            final UnitCategory category = mCategories.get(i);
            final Chip chip = (Chip) LayoutInflater.from(context)
                    .inflate(R.layout.unit_category_chip, mCategoryPills, false);
            chip.setText(category.getDisplayName());
            chip.setContentDescription(category.getDisplayName());
            chip.setChecked(i == mCategoryIndex);
            chip.setOnClickListener(v -> selectCategory(categoryIndex));
            mCategoryPills.addView(chip);
        }
    }

    private void selectCategory(int position) {
        if (position < 0 || position >= mCategories.size() || position == mCategoryIndex) {
            return;
        }
        mCategoryIndex = position;
        mFromIndex = 0;
        mToIndex = Math.min(1, Math.max(0, currentUnitCount() - 1));
        mToSecondaryIndex = Math.min(2, Math.max(0, currentUnitCount() - 1));
        configureUnitDropdowns();
        updateLabels();
        redisplay();
    }

    private void configureUnitDropdowns() {
        if (mFromView != null) {
            mFromView.setOnClickListener(v -> showUnitDropdown(SELECTOR_FROM));
        }
        if (mToView != null) {
            mToView.setOnClickListener(v -> showUnitDropdown(SELECTOR_TO));
        }
        if (mToSecondaryView != null) {
            mToSecondaryView.setOnClickListener(v -> showUnitDropdown(SELECTOR_TO_SECONDARY));
        }
    }

    private void showUnitDropdown(int selector) {
        final UnitCategory category = currentCategory();
        final TextView anchor = selector == SELECTOR_FROM ? mFromView
                : selector == SELECTOR_TO ? mToView : mToSecondaryView;
        if (category == null || anchor == null || mOpenDropdown != null) {
            return;
        }
        final PopupMenu popup = createPopup(anchor);
        final List<String> labels = unitMenuNames(category);
        for (int i = 0; i < labels.size(); i++) {
            // Selection is already visible on the anchor, so menu rows intentionally have no
            // checkbox/checkmark.
            popup.getMenu().add(Menu.NONE, i + 1, i, labels.get(i));
        }
        popup.setOnMenuItemClickListener(item -> {
            onUnitMenuItemSelected(selector, item.getItemId() - 1);
            return true;
        });
        popup.show();
    }

    @NonNull
    private PopupMenu createPopup(@NonNull TextView anchor) {
        final PopupMenu popup = new PopupMenu(anchor.getContext(), anchor);
        mOpenDropdown = popup;
        popup.setOnDismissListener(dismissed -> {
            if (mOpenDropdown == dismissed) {
                mOpenDropdown = null;
            }
        });
        return popup;
    }

    private void onUnitMenuItemSelected(int selector, int position) {
        final UnitCategory category = currentCategory();
        if (category == null) {
            return;
        }
        final int unitCount = category.getUnits().size();
        if (!category.isAffine() && position == unitCount) {
            // Restore the current value while the form is open instead of displaying the action
            // label as though it were a selected unit.
            updateLabels();
            showCustomUnitDialog(selector);
            return;
        }
        if (position < 0 || position >= unitCount) {
            updateLabels();
            return;
        }
        if (selector == SELECTOR_FROM) {
            mFromIndex = position;
        } else if (selector == SELECTOR_TO) {
            mToIndex = position;
        } else {
            mToSecondaryIndex = position;
        }
        updateLabels();
        redisplay();
    }

    private void showCustomUnitDialog(int selector) {
        final ToolHost host = mHost;
        final UnitRepository repository = mRepository;
        final UnitCategory category = currentCategory();
        if (host == null || repository == null || category == null || category.isAffine()
                || category.getUnits().isEmpty()) {
            return;
        }
        final Context context = host.getContext();
        final View content = LayoutInflater.from(context)
                .inflate(R.layout.dialog_custom_unit, null);
        final TextInputLayout nameLayout = content.findViewById(R.id.custom_unit_name_layout);
        final TextInputLayout valueLayout = content.findViewById(R.id.custom_unit_value_layout);
        final TextInputEditText nameInput = content.findViewById(R.id.custom_unit_name);
        final TextInputEditText valueInput = content.findViewById(R.id.custom_unit_value);
        final MaterialAutoCompleteTextView baseDropdown =
                content.findViewById(R.id.custom_unit_base);

        // Snapshot the units shown in this modal form so selection remains stable.
        final List<UnitDef> baseUnits = new ArrayList<>(category.getUnits());
        final List<String> baseNames = new ArrayList<>();
        for (UnitDef unit : baseUnits) {
            baseNames.add(unit.getDisplayName());
        }
        baseDropdown.setAdapter(dropdownAdapter(context, baseNames));
        baseDropdown.setThreshold(1);
        final int[] selectedBase = {baseUnitIndex(category)};
        baseDropdown.setText(baseUnits.get(selectedBase[0]).getDisplayName(), false);
        baseDropdown.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < baseUnits.size()) {
                selectedBase[0] = position;
            }
        });

        final AlertDialog dialog = new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.custom_unit_title)
                .setView(content)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.custom_unit_add, null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    nameLayout.setError(null);
                    valueLayout.setError(null);

                    final String name = nameInput.getText() == null
                            ? "" : nameInput.getText().toString().trim();
                    if (name.isEmpty()) {
                        nameLayout.setError(context.getString(R.string.custom_unit_name_required));
                        return;
                    }
                    if (hasUnitName(category, name)) {
                        nameLayout.setError(
                                context.getString(R.string.custom_unit_name_duplicate));
                        return;
                    }

                    final String valueText = valueInput.getText() == null
                            ? "" : valueInput.getText().toString().trim();
                    final BigDecimal conversionValue;
                    try {
                        conversionValue = new BigDecimal(valueText);
                    } catch (NumberFormatException e) {
                        valueLayout.setError(
                                context.getString(R.string.custom_unit_value_invalid));
                        return;
                    }
                    if (conversionValue.signum() <= 0) {
                        valueLayout.setError(
                                context.getString(R.string.custom_unit_value_invalid));
                        return;
                    }

                    final UnitDef selected = baseUnits.get(selectedBase[0]);
                    if (selected.getFactor() == null) {
                        valueLayout.setError(
                                context.getString(R.string.custom_unit_value_invalid));
                        return;
                    }
                    // Example: 1 new unit = 2 ft, and 1 ft = 0.3048 m, therefore the stored
                    // category-base factor for the new unit is 0.6096 m.
                    final BigDecimal factor = conversionValue.multiply(selected.getFactor());
                    final UnitDef added = repository.addCustomUnit(
                            category.getId(), name, factor);
                    if (added == null) {
                        valueLayout.setError(
                                context.getString(R.string.custom_unit_save_failed));
                        return;
                    }

                    mCategories = repository.getCategories();
                    final int addedIndex = indexOfUnitId(currentCategory(), added.getId());
                    if (selector == SELECTOR_FROM) {
                        mFromIndex = addedIndex;
                    } else if (selector == SELECTOR_TO) {
                        mToIndex = addedIndex;
                    } else {
                        mToSecondaryIndex = addedIndex;
                    }
                    configureUnitDropdowns();
                    updateLabels();
                    redisplay();
                    dialog.dismiss();
                }));
        dialog.show();
    }

    private void swapUnits() {
        final int tmp = mFromIndex;
        mFromIndex = mToIndex;
        mToIndex = tmp;
        updateLabels();
        redisplay();
    }

    private void updateLabels() {
        final UnitCategory category = currentCategory();
        if (category == null) {
            return;
        }
        if (mCategoryPills != null) {
            for (int i = 0; i < mCategoryPills.getChildCount(); i++) {
                final View child = mCategoryPills.getChildAt(i);
                if (child instanceof Chip) {
                    ((Chip) child).setChecked(i == mCategoryIndex);
                }
            }
        }
        if (mFromView != null && !category.getUnits().isEmpty()) {
            mFromView.setText(category.getUnits().get(clamp(mFromIndex)).getDisplayName());
        }
        if (mToView != null && !category.getUnits().isEmpty()) {
            mToView.setText(category.getUnits().get(clamp(mToIndex)).getDisplayName());
        }
        if (mToSecondaryView != null && !category.getUnits().isEmpty()) {
            mToSecondaryView.setText(category.getUnits()
                    .get(clamp(mToSecondaryIndex)).getDisplayName());
        }
    }

    private void updateSecondaryVisibility() {
        if (mSecondaryRow != null) {
            mSecondaryRow.setVisibility(mSecondaryEnabled ? View.VISIBLE : View.GONE);
        }
    }

    @NonNull
    private static ArrayAdapter<String> dropdownAdapter(@NonNull Context context,
            @NonNull List<String> labels) {
        return new ArrayAdapter<>(context, R.layout.tool_dropdown_item, labels);
    }

    // ---- computation & display ----

    private void redisplay() {
        final ToolHost host = mHost;
        if (host == null) {
            return;
        }
        if (mCategories.isEmpty()) {
            if (mInputView != null) {
                mInputView.setText("");
            }
            if (mResultView != null) {
                mResultView.setText(host.getContext().getString(R.string.tool_unit_no_data));
            }
            host.setToolFormula("");
            host.setToolResult("");
            return;
        }
        final UnitCategory category = currentCategory();
        final UnitDef from = category.getUnits().get(clamp(mFromIndex));
        final UnitDef to = category.getUnits().get(clamp(mToIndex));
        final UnitDef toSecondary = category.getUnits().get(clamp(mToSecondaryIndex));
        final BigDecimal value = mInput.getValue();

        final String resultText;
        final String secondaryResultText;
        if (value == null) {
            resultText = "—";
            secondaryResultText = "—";
        } else {
            final BigDecimal out = convert(value, category, from, to);
            final BigDecimal secondaryOut = convert(value, category, from, toSecondary);
            resultText = (out == null ? "—" : format(out));
            secondaryResultText = secondaryOut == null ? "—" : format(secondaryOut);
        }

        if (mInputView != null) {
            mInputView.setText(mInput.getDisplayText());
            ((EditText) mInputView).setSelection(mCaret < 0
                    ? mInputView.length() : Math.min(mCaret, mInputView.length()));
        }
        if (mResultView != null) {
            mResultView.setText(resultText);
        }
        if (mSecondaryResultView != null) {
            mSecondaryResultView.setText(secondaryResultText);
        }
        host.setToolFormula("");
        host.setToolResult("");
    }

    @Nullable
    private BigDecimal convert(@NonNull BigDecimal value, @NonNull UnitCategory category,
            @NonNull UnitDef from, @NonNull UnitDef to) {
        if (category.isAffine()) {
            final TemperatureConversion.Scale fromScale =
                    TemperatureConversion.scaleFromUnitId(from.getId());
            final TemperatureConversion.Scale toScale =
                    TemperatureConversion.scaleFromUnitId(to.getId());
            if (fromScale == null || toScale == null) {
                return null;
            }
            return TemperatureConversion.convert(value, fromScale, toScale, MC);
        }
        if (from.getFactor() == null || to.getFactor() == null) {
            return null;
        }
        return UnitConversion.convert(value, from.getFactor(), to.getFactor(), MC);
    }

    @NonNull
    private static String format(@NonNull BigDecimal value) {
        BigDecimal rounded = value.round(DISPLAY_MC).stripTrailingZeros();
        if (rounded.scale() < 0) {
            rounded = rounded.setScale(0, RoundingMode.HALF_UP);
        }
        final String text = rounded.toPlainString();
        return text.equals("-0") ? "0" : text;
    }

    // ---- helpers ----

    private int currentUnitCount() {
        final UnitCategory category = currentCategory();
        return category == null ? 0 : category.getUnits().size();
    }

    @Nullable
    private UnitCategory currentCategory() {
        if (mCategoryIndex < 0 || mCategoryIndex >= mCategories.size()) {
            return null;
        }
        return mCategories.get(mCategoryIndex);
    }

    private int clamp(int index) {
        final UnitCategory category = currentCategory();
        if (category == null || category.getUnits().isEmpty()) {
            return 0;
        }
        return Math.max(0, Math.min(index, category.getUnits().size() - 1));
    }

    private int baseUnitIndex(@NonNull UnitCategory category) {
        final String baseId = category.getBaseUnitId();
        if (baseId != null) {
            for (int i = 0; i < category.getUnits().size(); i++) {
                if (baseId.equals(category.getUnits().get(i).getId())) {
                    return i;
                }
            }
        }
        return 0;
    }

    private static int indexOfUnitId(@Nullable UnitCategory category, @NonNull String id) {
        if (category != null) {
            for (int i = 0; i < category.getUnits().size(); i++) {
                if (id.equals(category.getUnits().get(i).getId())) {
                    return i;
                }
            }
        }
        return 0;
    }

    private static boolean hasUnitName(@NonNull UnitCategory category, @NonNull String name) {
        for (UnitDef unit : category.getUnits()) {
            if (name.equalsIgnoreCase(unit.getDisplayName())) {
                return true;
            }
        }
        return false;
    }

    @NonNull
    private List<String> unitMenuNames(@NonNull UnitCategory category) {
        final List<String> names = new ArrayList<>();
        for (UnitDef unit : category.getUnits()) {
            names.add(unit.getDisplayName());
        }
        if (!category.isAffine() && mHost != null) {
            names.add(mHost.getContext().getString(R.string.custom_unit_add_item));
        }
        return names;
    }
}
