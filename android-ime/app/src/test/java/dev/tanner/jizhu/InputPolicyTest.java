package dev.tanner.jizhu;

import android.text.InputType;
import android.view.inputmethod.EditorInfo;

import org.junit.Test;

import static dev.tanner.jizhu.InputPolicy.Mode;
import static org.junit.Assert.*;

public class InputPolicyTest {
    @Test public void nonTextClassesAndNullInputsAreDirectOnlyWithNoLearning() {
        int[] nonTextTypes = {
                InputType.TYPE_NULL,
                InputType.TYPE_CLASS_NUMBER,
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL,
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD,
                InputType.TYPE_CLASS_PHONE,
                InputType.TYPE_CLASS_DATETIME,
                InputType.TYPE_CLASS_DATETIME | InputType.TYPE_DATETIME_VARIATION_DATE,
                0x00000005 // unknown class
        };
        for (int inputType : nonTextTypes) {
            InputPolicy policy = InputPolicy.classify(inputType, 0);
            assertEquals("inputType=" + inputType, Mode.DIRECT_ONLY, policy.mode());
            assertTrue("inputType=" + inputType, policy.directOnly());
            assertTrue("inputType=" + inputType, policy.noLearning());
            assertFalse("inputType=" + inputType, policy.defaultChinese(true));
            assertFalse("inputType=" + inputType, policy.persistsLanguagePreference());
        }

        InputPolicy nullInfo = InputPolicy.classify(null);
        assertEquals(Mode.DIRECT_ONLY, nullInfo.mode());
        assertTrue(nullInfo.noLearning());

        InputPolicy zeroWithPrivate = InputPolicy.classify(0, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        assertEquals(Mode.DIRECT_ONLY, zeroWithPrivate.mode());
        assertTrue(zeroWithPrivate.noLearning());
    }

    @Test public void passwordTextVariationsAreDirectOnlyWithNoLearning() {
        int[] passwordVariations = {
                InputType.TYPE_TEXT_VARIATION_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        };
        for (int variation : passwordVariations) {
            InputPolicy policy = InputPolicy.classify(InputType.TYPE_CLASS_TEXT | variation, 0);
            assertEquals(Mode.DIRECT_ONLY, policy.mode());
            assertTrue(policy.directOnly());
            assertTrue(policy.noLearning());
            assertFalse(policy.defaultChinese(true));
            assertFalse(policy.persistsLanguagePreference());
        }
    }

    @Test public void uriAndEmailVariationsAreLatinDefaultSwitchable() {
        int[] latinVariations = {
                InputType.TYPE_TEXT_VARIATION_URI,
                InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
        };
        for (int variation : latinVariations) {
            int inputType = InputType.TYPE_CLASS_TEXT | variation | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
            InputPolicy normal = InputPolicy.classify(inputType, EditorInfo.IME_ACTION_GO);
            assertEquals(Mode.LATIN_DEFAULT_SWITCHABLE, normal.mode());
            assertFalse(normal.directOnly());
            assertFalse("URI/email must not collide with TYPE_NUMBER_VARIATION_PASSWORD", normal.noLearning());
            assertFalse(normal.defaultChinese(true));
            assertFalse(normal.defaultChinese(false));
            assertFalse(normal.persistsLanguagePreference());

            InputPolicy incognito = InputPolicy.classify(inputType,
                    EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
            assertEquals(Mode.LATIN_DEFAULT_SWITCHABLE, incognito.mode());
            assertFalse(incognito.directOnly());
            assertTrue(incognito.noLearning());
            assertFalse(incognito.defaultChinese(true));
            assertFalse(incognito.persistsLanguagePreference());
        }
    }

    @Test public void otherTextVariationsAreChineseDefaultAndRespectNoLearningFlag() {
        int[] chineseVariations = {
                InputType.TYPE_TEXT_VARIATION_NORMAL,
                InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE,
                InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE,
                InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT,
                InputType.TYPE_TEXT_VARIATION_FILTER,
                InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT,
                InputType.TYPE_TEXT_VARIATION_PERSON_NAME,
                InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS,
                InputType.TYPE_TEXT_VARIATION_PHONETIC
        };
        for (int variation : chineseVariations) {
            int inputType = InputType.TYPE_CLASS_TEXT | variation | InputType.TYPE_TEXT_FLAG_MULTI_LINE;
            InputPolicy normal = InputPolicy.classify(inputType, EditorInfo.IME_ACTION_SEARCH);
            assertEquals("variation=" + variation, Mode.CHINESE_DEFAULT, normal.mode());
            assertFalse(normal.directOnly());
            assertFalse(normal.noLearning());
            assertTrue(normal.defaultChinese(true));
            assertFalse(normal.defaultChinese(false));
            assertTrue(normal.persistsLanguagePreference());

            InputPolicy incognito = InputPolicy.classify(inputType,
                    EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
            assertEquals("variation=" + variation, Mode.CHINESE_DEFAULT, incognito.mode());
            assertFalse(incognito.directOnly());
            assertTrue(incognito.noLearning());
            assertTrue(incognito.defaultChinese(true));
            assertFalse(incognito.defaultChinese(false));
            assertTrue(incognito.persistsLanguagePreference());
        }
    }

    @Test public void unknownTextVariationsDefaultToNoLearning() {
        int[] unknownVariations = {
                0x00000100, // future/unlisted text variation
                0x00000f00
        };
        for (int variation : unknownVariations) {
            int inputType = InputType.TYPE_CLASS_TEXT | variation | InputType.TYPE_TEXT_FLAG_MULTI_LINE;
            InputPolicy policy = InputPolicy.classify(inputType, EditorInfo.IME_ACTION_SEARCH);
            assertEquals("variation=" + variation, Mode.CHINESE_DEFAULT, policy.mode());
            assertFalse(policy.directOnly());
            assertTrue("Unknown variation must conservatively disable learning", policy.noLearning());
            assertTrue(policy.defaultChinese(true));
            assertEquals("简体拼音 · 无痕", policy.modeLabel(true, true, false));
            assertEquals("英文 · 无痕", policy.modeLabel(false, true, false));
        }
    }

    @Test public void numericClassPreservesNumericKeyboardStartup() {
        assertTrue(InputPolicy.isNumericClass(InputType.TYPE_CLASS_NUMBER));
        assertTrue(InputPolicy.isNumericClass(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD));
        assertTrue(InputPolicy.isNumericClass(InputType.TYPE_CLASS_PHONE));
        assertTrue(InputPolicy.isNumericClass(InputType.TYPE_CLASS_DATETIME));
        assertFalse(InputPolicy.isNumericClass(InputType.TYPE_NULL));
        assertFalse(InputPolicy.isNumericClass(InputType.TYPE_CLASS_TEXT));
        assertFalse(InputPolicy.isNumericClass(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD));
    }

    @Test public void numericVariantClassifiesAllNumericFlagsAndVariations() {
        assertEquals(InputPolicy.NumericVariant.NUMBER,
                InputPolicy.numericVariant(InputType.TYPE_CLASS_NUMBER));
        assertEquals(InputPolicy.NumericVariant.NUMBER,
                InputPolicy.numericVariant(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_NORMAL));
        assertEquals(InputPolicy.NumericVariant.NUMBER_DECIMAL,
                InputPolicy.numericVariant(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL));
        assertEquals(InputPolicy.NumericVariant.NUMBER_SIGNED,
                InputPolicy.numericVariant(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED));
        assertEquals(InputPolicy.NumericVariant.NUMBER_SIGNED_DECIMAL,
                InputPolicy.numericVariant(InputType.TYPE_CLASS_NUMBER
                        | InputType.TYPE_NUMBER_FLAG_SIGNED
                        | InputType.TYPE_NUMBER_FLAG_DECIMAL));
        assertEquals(InputPolicy.NumericVariant.PIN,
                InputPolicy.numericVariant(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD));
        assertEquals(InputPolicy.NumericVariant.PIN,
                InputPolicy.numericVariant(InputType.TYPE_CLASS_NUMBER
                        | InputType.TYPE_NUMBER_VARIATION_PASSWORD
                        | InputType.TYPE_NUMBER_FLAG_DECIMAL
                        | InputType.TYPE_NUMBER_FLAG_SIGNED));
        assertEquals(InputPolicy.NumericVariant.PHONE,
                InputPolicy.numericVariant(InputType.TYPE_CLASS_PHONE));
        assertEquals(InputPolicy.NumericVariant.DATETIME,
                InputPolicy.numericVariant(InputType.TYPE_CLASS_DATETIME));
        assertEquals(InputPolicy.NumericVariant.DATETIME,
                InputPolicy.numericVariant(InputType.TYPE_CLASS_DATETIME | InputType.TYPE_DATETIME_VARIATION_DATE));
        assertEquals(InputPolicy.NumericVariant.DATETIME,
                InputPolicy.numericVariant(InputType.TYPE_CLASS_DATETIME | InputType.TYPE_DATETIME_VARIATION_TIME));
        assertEquals(InputPolicy.NumericVariant.NONE,
                InputPolicy.numericVariant(InputType.TYPE_NULL));
        assertEquals(InputPolicy.NumericVariant.NONE,
                InputPolicy.numericVariant(InputType.TYPE_CLASS_TEXT));
        assertEquals(InputPolicy.NumericVariant.NONE,
                InputPolicy.numericVariant(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD));
        assertEquals(InputPolicy.NumericVariant.NONE,
                InputPolicy.numericVariant(0x00000005));

        int[] samples = {
                InputType.TYPE_NULL,
                InputType.TYPE_CLASS_TEXT,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI,
                InputType.TYPE_CLASS_NUMBER,
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL,
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED,
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED | InputType.TYPE_NUMBER_FLAG_DECIMAL,
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD,
                InputType.TYPE_CLASS_PHONE,
                InputType.TYPE_CLASS_DATETIME,
                InputType.TYPE_CLASS_DATETIME | InputType.TYPE_DATETIME_VARIATION_TIME,
                0x00000005
        };
        for (int sample : samples) {
            assertEquals("inputType=" + sample,
                    InputPolicy.numericVariant(sample) != InputPolicy.NumericVariant.NONE,
                    InputPolicy.isNumericClass(sample));
        }
    }

    @Test public void numericLayerRoundTripsBetweenNumericPadLettersAnd123Key() {
        int[] numericTypes = {
                InputType.TYPE_CLASS_NUMBER,
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL,
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED | InputType.TYPE_NUMBER_FLAG_DECIMAL,
                InputType.TYPE_CLASS_PHONE,
                InputType.TYPE_CLASS_DATETIME
        };
        for (int inputType : numericTypes) {
            InputPolicy.NumericVariant expectedVariant = InputPolicy.numericVariant(inputType);
            InputPolicy.LayerState start = InputPolicy.LayerState.startInput(inputType);
            assertEquals("inputType=" + inputType, expectedVariant, start.variant());
            assertTrue("inputType=" + inputType, start.numericPad());
            assertTrue("inputType=" + inputType, start.showNumeric());
            assertFalse("inputType=" + inputType, start.symbols());
            assertFalse("inputType=" + inputType, start.showSymbols());
            assertFalse("inputType=" + inputType, start.showLetters());

            // Tapping ABC exits dedicated numeric pad to the letter layer.
            InputPolicy.LayerState afterAbc = start.exitNumericPad();
            assertEquals(expectedVariant, afterAbc.variant());
            assertFalse(afterAbc.numericPad());
            assertFalse(afterAbc.showNumeric());
            assertFalse(afterAbc.symbols());
            assertFalse(afterAbc.showSymbols());
            assertTrue(afterAbc.showLetters());

            // Tapping 123 from the letter layer in the same numeric field restores numericPad and clears symbols.
            InputPolicy.LayerState after123 = afterAbc.toggleSymbols();
            assertEquals(expectedVariant, after123.variant());
            assertTrue(after123.numericPad());
            assertTrue(after123.showNumeric());
            assertFalse(after123.symbols());
            assertFalse(after123.showSymbols());
            assertFalse(after123.moreSymbols());
            assertFalse(after123.showLetters());

            // Repeated ABC -> 123 round-trip stays consistent.
            InputPolicy.LayerState secondRound = after123.exitNumericPad().toggleSymbols();
            assertEquals(after123, secondRound);
        }

        // Non-numeric fields keep standard letters <-> symbols toggling via 123 / ABC.
        InputPolicy.LayerState textStart = InputPolicy.LayerState.startInput(InputType.TYPE_CLASS_TEXT);
        assertEquals(InputPolicy.NumericVariant.NONE, textStart.variant());
        assertFalse(textStart.showNumeric());
        assertTrue(textStart.showLetters());

        InputPolicy.LayerState textSymbols = textStart.toggleSymbols();
        assertFalse(textSymbols.numericPad());
        assertFalse(textSymbols.showNumeric());
        assertTrue(textSymbols.symbols());
        assertTrue(textSymbols.showSymbols());
        assertFalse(textSymbols.showLetters());

        InputPolicy.LayerState textMore = textSymbols.toggleMoreSymbols();
        assertTrue(textMore.moreSymbols());

        InputPolicy.LayerState textBackToLetters = textMore.toggleSymbols();
        assertFalse(textBackToLetters.numericPad());
        assertFalse(textBackToLetters.symbols());
        assertFalse(textBackToLetters.moreSymbols());
        assertTrue(textBackToLetters.showLetters());
    }

    @Test public void uiModeOnlyConfigRestartPreservesNumericAbcLayerWithoutWeakeningResets() {
        int phoneType = InputType.TYPE_CLASS_PHONE;
        int numberType = InputType.TYPE_CLASS_NUMBER;
        InputPolicy.LayerState phoneAbc = InputPolicy.LayerState.startInput(phoneType).exitNumericPad();
        assertEquals(InputPolicy.NumericVariant.PHONE, phoneAbc.variant());
        assertFalse(phoneAbc.showNumeric());
        assertTrue(phoneAbc.showLetters());

        // Switching light/dark mode (uiMode-only config restart) on the same numeric variant keeps ABC layer.
        InputPolicy.LayerState afterThemeSwitch = phoneAbc.onStartInput(phoneType, true, true, false);
        assertEquals(phoneAbc, afterThemeSwitch);
        assertFalse(afterThemeSwitch.showNumeric());
        assertTrue(afterThemeSwitch.showLetters());

        // Real field switch (restarting == false), non-uiMode restart, policy change, or numeric variant change
        // must reset back to the incoming field's default numeric keypad.
        assertTrue(phoneAbc.onStartInput(phoneType, true, false, false).showNumeric());
        assertTrue(phoneAbc.onStartInput(phoneType, false, true, false).showNumeric());
        assertTrue(phoneAbc.onStartInput(phoneType, true, true, true).showNumeric());
        InputPolicy.LayerState switchedVariant = phoneAbc.onStartInput(numberType, true, true, false);
        assertEquals(InputPolicy.NumericVariant.NUMBER, switchedVariant.variant());
        assertTrue(switchedVariant.showNumeric());
    }

    @Test public void modeLabelDistinguishesDirectChineseEnglishAndPrivateNoLearning() {
        InputPolicy direct = InputPolicy.classify(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, 0);
        assertEquals("直接输入", direct.modeLabel(false, true, false));
        assertEquals("直接输入", direct.modeLabel(false, false, true));

        InputPolicy normal = InputPolicy.classify(InputType.TYPE_CLASS_TEXT, 0);
        assertEquals("简体拼音", normal.modeLabel(true, true, false));
        assertEquals("英文", normal.modeLabel(false, true, false));
        assertEquals("正在加载拼音词库…", normal.modeLabel(true, false, true));
        assertEquals("拼音词库加载失败", normal.modeLabel(true, false, false));

        InputPolicy incognito = InputPolicy.classify(InputType.TYPE_CLASS_TEXT,
                EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        assertEquals("简体拼音 · 无痕", incognito.modeLabel(true, true, false));
        assertEquals("英文 · 无痕", incognito.modeLabel(false, true, false));
        assertEquals("正在加载拼音词库…", incognito.modeLabel(true, false, true));
        assertEquals("拼音词库加载失败", incognito.modeLabel(true, false, false));

        InputPolicy incognitoUri = InputPolicy.classify(
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI,
                EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        assertEquals("英文 · 无痕", incognitoUri.modeLabel(false, true, false));
        assertEquals("简体拼音 · 无痕", incognitoUri.modeLabel(true, true, false));

        // When Rime.clear() fails to switch schema, Chinese mode surfaces a direct-output fallback notice.
        assertEquals("无痕词库异常 · 直出", incognito.modeLabel(true, true, false, true));
        assertEquals("英文 · 无痕", incognito.modeLabel(false, true, false, true));
        assertEquals("无痕词库异常 · 直出", incognitoUri.modeLabel(true, true, false, true));
        assertEquals("英文 · 无痕", incognitoUri.modeLabel(false, true, false, true));
        assertEquals("拼音词库异常 · 直出", normal.modeLabel(true, true, false, true));
        assertEquals("直接输入", direct.modeLabel(true, true, false, true));
    }

    @Test public void toolbarModeLabelShowsLanguageAndNoLearningState() {
        InputPolicy direct = InputPolicy.classify(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, 0);
        assertEquals("直", direct.toolbarModeLabel(false, true, false, false));
        assertEquals("直", direct.toolbarModeLabel(true, false, true, false));
        assertEquals("直", direct.toolbarModeLabel(true, false, false, false));
        assertEquals("直", direct.toolbarModeLabel(true, true, false, true));

        InputPolicy normal = InputPolicy.classify(InputType.TYPE_CLASS_TEXT, 0);
        assertEquals("中", normal.toolbarModeLabel(true, true, false, false));
        assertEquals("英", normal.toolbarModeLabel(false, true, false, false));
        assertEquals("…", normal.toolbarModeLabel(true, false, true, false));
        assertEquals("…", normal.toolbarModeLabel(false, false, true, false));
        assertEquals("!", normal.toolbarModeLabel(true, false, false, false));
        assertEquals("!", normal.toolbarModeLabel(false, false, false, false));
        assertEquals("!", normal.toolbarModeLabel(true, true, false, true));
        assertEquals("!", normal.toolbarModeLabel(false, true, false, true));

        InputPolicy incognito = InputPolicy.classify(InputType.TYPE_CLASS_TEXT,
                EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        assertEquals("中·无痕", incognito.toolbarModeLabel(true, true, false, false));
        assertEquals("英·无痕", incognito.toolbarModeLabel(false, true, false, false));
        assertEquals("…", incognito.toolbarModeLabel(true, false, true, false));
        assertEquals("…", incognito.toolbarModeLabel(false, false, true, false));
        assertEquals("!", incognito.toolbarModeLabel(true, false, false, false));
        assertEquals("!", incognito.toolbarModeLabel(false, false, false, false));
        assertEquals("!", incognito.toolbarModeLabel(true, true, false, true));
        assertEquals("!", incognito.toolbarModeLabel(false, true, false, true));

        InputPolicy incognitoUri = InputPolicy.classify(
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI,
                EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        assertEquals("英·无痕", incognitoUri.toolbarModeLabel(false, true, false, false));
        assertEquals("中·无痕", incognitoUri.toolbarModeLabel(true, true, false, false));

        InputPolicy unknownVariation = InputPolicy.classify(InputType.TYPE_CLASS_TEXT | 0x00000100, 0);
        assertTrue(unknownVariation.noLearning());
        assertEquals("中·无痕", unknownVariation.toolbarModeLabel(true, true, false, false));
        assertEquals("英·无痕", unknownVariation.toolbarModeLabel(false, true, false, false));
        assertEquals("…", unknownVariation.toolbarModeLabel(true, false, true, false));
        assertEquals("!", unknownVariation.toolbarModeLabel(true, true, false, true));
    }

    @Test public void restartingSameFieldPreservesManualLanguageToggle() {
        InputPolicy uri = InputPolicy.classify(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI, 0);
        InputPolicy incognitoUri = InputPolicy.classify(
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI,
                EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        InputPolicy password = InputPolicy.classify(
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, 0);
        InputPolicy.FieldKey addressBar = new InputPolicy.FieldKey("com.android.chrome", 42, "url_bar");
        InputPolicy.FieldKey otherField = new InputPolicy.FieldKey("com.android.chrome", 99, "search_box");

        // Initial focus in URI field defaults to English even when global preference is Chinese.
        assertFalse(uri.resolveFieldChinese(true, false, InputPolicy.DEFAULT, null, addressBar, true));
        // Same-field restart after manually switching to Chinese preserves Chinese.
        assertTrue(uri.resolveFieldChinese(true, true, uri, addressBar, addressBar, true));
        // Same-field restart when still English preserves English.
        assertFalse(uri.resolveFieldChinese(true, true, uri, addressBar, addressBar, false));
        // Non-restart reconnect (e.g. leaving and re-entering the field) resets to Latin default.
        assertFalse(uri.resolveFieldChinese(true, false, uri, addressBar, addressBar, true));
        // Restarting after onFinishInput (previousField == null) resets to Latin default.
        assertFalse(uri.resolveFieldChinese(true, true, uri, null, addressBar, true));
        // Restarting into a different field resets to Latin default.
        assertFalse(uri.resolveFieldChinese(true, true, uri, addressBar, otherField, true));
        // Restarting with a changed policy (e.g. incognito flag toggled) resets to Latin default.
        assertFalse(incognitoUri.resolveFieldChinese(true, true, uri, addressBar, addressBar, true));
        // Direct-only fields never keep Chinese mode even on same-field restart.
        assertFalse(password.resolveFieldChinese(true, true, password, addressBar, addressBar, true));
        // Null EditorInfo produces null FieldKey.
        assertNull(InputPolicy.FieldKey.of(null));
    }

    @Test public void resolveEnterActionPrioritizesImeOverrideStates() {
        int sendOptions = EditorInfo.IME_ACTION_SEND;
        int singleLineText = InputType.TYPE_CLASS_TEXT;

        // Pending text takes highest precedence over composing, voice transcript, and editor action.
        InputPolicy.EnterAction retry = InputPolicy.resolveEnterAction(true, true, true, singleLineText, sendOptions);
        assertEquals(InputPolicy.EnterKind.FLUSH_RAW, retry.kind());
        assertEquals("重试", retry.label());
        assertFalse(retry.useIcon());
        assertEquals(retry, InputPolicy.resolveEnterAction(true, true, true, null));

        // Active composition takes precedence over voice transcript and editor action.
        InputPolicy.EnterAction raw = InputPolicy.resolveEnterAction(true, false, true, singleLineText, sendOptions);
        assertEquals(InputPolicy.EnterKind.FLUSH_RAW, raw.kind());
        assertEquals("原文", raw.label());
        assertFalse(raw.useIcon());
        assertEquals(raw, InputPolicy.resolveEnterAction(true, false, true, null));

        // Active voice transcript takes precedence over editor action and null EditorInfo.
        InputPolicy.EnterAction confirm = InputPolicy.resolveEnterAction(false, false, true, singleLineText, sendOptions);
        assertEquals(InputPolicy.EnterKind.CONFIRM_VOICE, confirm.kind());
        assertEquals("确认", confirm.label());
        assertFalse(confirm.useIcon());
        assertEquals(confirm, InputPolicy.resolveEnterAction(false, false, true, null));
    }

    @Test public void resolveEnterActionMapsAllExplicitEditorActions() {
        int[] actions = {
                EditorInfo.IME_ACTION_DONE,
                EditorInfo.IME_ACTION_NEXT,
                EditorInfo.IME_ACTION_PREVIOUS,
                EditorInfo.IME_ACTION_SEARCH,
                EditorInfo.IME_ACTION_SEND,
                EditorInfo.IME_ACTION_GO
        };
        String[] labels = {"完成", "下一项", "上一项", "搜索", "发送", "前往"};
        int[] inputTypes = {
                InputType.TYPE_CLASS_TEXT,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE,
                InputType.TYPE_CLASS_NUMBER
        };
        for (int inputType : inputTypes) {
            for (int i = 0; i < actions.length; i++) {
                InputPolicy.EnterAction resolved = InputPolicy.resolveEnterAction(
                        false, false, false, inputType, actions[i]);
                assertEquals("action=" + actions[i], InputPolicy.EnterKind.EDITOR_ACTION, resolved.kind());
                assertEquals("action=" + actions[i], labels[i], resolved.label());
                assertFalse("action=" + actions[i], resolved.useIcon());
            }
        }
    }

    @Test public void resolveEnterActionTreatsNoEnterActionNoneAndNullEditorInfoAsNewline() {
        InputPolicy.EnterAction nullInfo = InputPolicy.resolveEnterAction(false, false, false, null);
        assertEquals(InputPolicy.EnterKind.NEWLINE_KEY, nullInfo.kind());
        assertEquals("换行", nullInfo.label());
        assertTrue(nullInfo.useIcon());

        InputPolicy.EnterAction noEnterFlag = InputPolicy.resolveEnterAction(
                false, false, false,
                InputType.TYPE_CLASS_TEXT,
                EditorInfo.IME_ACTION_SEND | EditorInfo.IME_FLAG_NO_ENTER_ACTION);
        assertEquals(InputPolicy.EnterKind.NEWLINE_KEY, noEnterFlag.kind());
        assertEquals("换行", noEnterFlag.label());
        assertTrue(noEnterFlag.useIcon());

        InputPolicy.EnterAction actionNone = InputPolicy.resolveEnterAction(
                false, false, false,
                InputType.TYPE_CLASS_TEXT,
                EditorInfo.IME_ACTION_NONE);
        assertEquals(InputPolicy.EnterKind.NEWLINE_KEY, actionNone.kind());
        assertEquals("换行", actionNone.label());
        assertTrue(actionNone.useIcon());
    }

    @Test public void resolveEnterActionDistinguishesMultilineAndSingleLineUnspecified() {
        int[] multilineTypes = {
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE
        };
        for (int inputType : multilineTypes) {
            InputPolicy.EnterAction resolved = InputPolicy.resolveEnterAction(
                    false, false, false, inputType, EditorInfo.IME_ACTION_UNSPECIFIED);
            assertEquals("inputType=" + inputType, InputPolicy.EnterKind.NEWLINE_KEY, resolved.kind());
            assertEquals("换行", resolved.label());
            assertTrue(resolved.useIcon());
        }

        int[] singleLineOrNonTextTypes = {
                InputType.TYPE_CLASS_TEXT,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI,
                InputType.TYPE_CLASS_NUMBER,
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_TEXT_FLAG_MULTI_LINE,
                InputType.TYPE_CLASS_PHONE,
                InputType.TYPE_CLASS_DATETIME,
                InputType.TYPE_NULL
        };
        for (int inputType : singleLineOrNonTextTypes) {
            InputPolicy.EnterAction resolved = InputPolicy.resolveEnterAction(
                    false, false, false, inputType, EditorInfo.IME_ACTION_UNSPECIFIED);
            assertEquals("inputType=" + inputType, InputPolicy.EnterKind.EDITOR_ACTION, resolved.kind());
            assertEquals("换行", resolved.label());
            assertTrue(resolved.useIcon());
        }
    }
}
