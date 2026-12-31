#include "engine.h"
#include "popup_layout.h"
#include <commctrl.h>
#include <gdiplus.h>

#include <algorithm>
#include <cmath>
#include <vector>

namespace jizhu {
namespace {
using namespace Gdiplus;

constexpr UINT_PTR focusTimer = 2;
constexpr UINT_PTR flushTimer = 3;
constexpr UINT flushDelayMs = 1000;
constexpr UINT_PTR languageTimer = 4;
constexpr int shadow = 10;
constexpr int margin = 8;
constexpr int digitWidth = 15;
constexpr int gap = 2;
constexpr int rowHeight = 36;

LayoutRect toLayoutRect(const RECT& rect) {
    return {rect.left, rect.top, rect.right, rect.bottom};
}

WPARAM hitTarget(const std::vector<std::pair<RECT, WPARAM>>& targets, POINT point) {
    for (const auto& [box, key] : targets) {
        if (PtInRect(&box, point)) return key;
    }
    return 0;
}

UINT queryPopupDpi(HMONITOR monitor, HWND field, HWND popup) {
    const UINT fieldDpi = field ? GetDpiForWindow(field) : 0;
    const bool perMonitorAware =
        GetAwarenessFromDpiAwarenessContext(GetThreadDpiAwarenessContext()) == DPI_AWARENESS_PER_MONITOR_AWARE;
    UINT monitorDpi = 0;
    if (!fieldDpi && perMonitorAware && monitor) {
        if (HMODULE shcore = LoadLibraryExW(L"shcore.dll", nullptr, LOAD_LIBRARY_SEARCH_SYSTEM32)) {
            using GetDpiForMonitorFn = HRESULT(WINAPI*)(HMONITOR, int, UINT*, UINT*);
            if (auto getDpiForMonitor = reinterpret_cast<GetDpiForMonitorFn>(
                    reinterpret_cast<void*>(GetProcAddress(shcore, "GetDpiForMonitor")))) {
                UINT dpiX = 0;
                UINT dpiY = 0;
                if (SUCCEEDED(getDpiForMonitor(monitor, 0, &dpiX, &dpiY))) {
                    monitorDpi = dpiX ? dpiX : dpiY;
                }
            }
            FreeLibrary(shcore);
        }
    }
    const UINT popupDpi = popup ? GetDpiForWindow(popup) : 0;
    return resolveDpi(fieldDpi, monitorDpi, popupDpi, perMonitorAware);
}

Color toGdiplusColor(PopupColor color) {
    return Color(color.a, color.r, color.g, color.b);
}

PopupTheme queryPopupTheme() {
    HIGHCONTRASTW hc{};
    hc.cbSize = sizeof(hc);
    const bool highContrast =
        SystemParametersInfoW(SPI_GETHIGHCONTRAST, sizeof(hc), &hc, 0) != FALSE &&
        (hc.dwFlags & HCF_HIGHCONTRASTON) != 0;
    PopupThemeQuery query{};
    query.highContrast = highContrast;
    if (highContrast) {
        query.highContrastColors = {
            static_cast<std::uint32_t>(GetSysColor(COLOR_WINDOW)),
            static_cast<std::uint32_t>(GetSysColor(COLOR_WINDOWTEXT)),
            static_cast<std::uint32_t>(GetSysColor(COLOR_WINDOWFRAME)),
            static_cast<std::uint32_t>(GetSysColor(COLOR_HIGHLIGHT)),
            static_cast<std::uint32_t>(GetSysColor(COLOR_HIGHLIGHTTEXT)),
            static_cast<std::uint32_t>(GetSysColor(COLOR_GRAYTEXT)),
            static_cast<std::uint32_t>(GetSysColor(COLOR_HOTLIGHT)),
        };
        return resolvePopupTheme(query);
    }
    DWORD appsUseLightTheme = 1;
    DWORD size = sizeof(appsUseLightTheme);
    const LSTATUS status = RegGetValueW(
        HKEY_CURRENT_USER,
        L"Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize",
        L"AppsUseLightTheme",
        RRF_RT_REG_DWORD,
        nullptr,
        &appsUseLightTheme,
        &size);
    query.hasAppsUseLightTheme = (status == ERROR_SUCCESS && size == sizeof(DWORD));
    query.appsUseLightTheme = (appsUseLightTheme != 0);
    return resolvePopupTheme(query);
}

void rounded(Graphics& graphics, RectF box, REAL radius, Color fill, Color border = Color(0u),
             REAL borderWidth = 1.0f, PopupBorderStyle borderStyle = PopupBorderStyle::solid) {
    GraphicsPath path;
    const REAL d = 2 * radius;
    path.AddArc(box.X, box.Y, d, d, 180, 90);
    path.AddArc(box.GetRight() - d, box.Y, d, d, 270, 90);
    path.AddArc(box.GetRight() - d, box.GetBottom() - d, d, d, 0, 90);
    path.AddArc(box.X, box.GetBottom() - d, d, d, 90, 90);
    path.CloseFigure();
    if (fill.GetA()) {
        SolidBrush brush(fill);
        graphics.FillPath(&brush, &path);
    }
    if (borderStyle != PopupBorderStyle::none && border.GetA() && borderWidth > 0.0f) {
        Pen pen(border, borderWidth);
        if (borderStyle == PopupBorderStyle::dashed) {
            pen.SetDashStyle(DashStyleDash);
        }
        graphics.DrawPath(&pen, &path);
    }
}

struct Choice {
    std::wstring word;
    RectF box;
};

void drawCaret(Graphics& graphics, const std::wstring& text, size_t caretIndex, const Font& font,
               const RectF& bounds, const StringFormat& format, const PopupTheme& theme) {
    if (caretIndex == std::wstring::npos) return;
    Pen caret(toGdiplusColor(theme.caret), 1.6f);
    if (text.empty()) {
        graphics.DrawLine(&caret, bounds.X, bounds.Y + 3, bounds.X, bounds.GetBottom() - 2);
        return;
    }
    const bool atEnd = caretIndex >= text.size();
    int start = int(atEnd ? text.size() - 1 : caretIndex);
    int length = 1;
    if (atEnd && start > 0 && IS_LOW_SURROGATE(text[start])) {
        --start;
        length = 2;
    } else if (!atEnd && start + 1 < int(text.size()) && IS_HIGH_SURROGATE(text[start])) {
        length = 2;
    }
    CharacterRange range(start, length);
    StringFormat position(&format);
    position.SetFormatFlags(position.GetFormatFlags() | StringFormatFlagsMeasureTrailingSpaces);
    position.SetMeasurableCharacterRanges(1, &range);
    Region region;
    if (graphics.MeasureCharacterRanges(text.c_str(), -1, &font, bounds, &position, 1, &region) != Ok) return;
    RectF tail;
    region.GetBounds(&tail, &graphics);
    if (tail.Height <= 0) return;
    REAL x = atEnd ? tail.GetRight() + 3 : tail.X - 1;
    graphics.DrawLine(&caret, x, tail.Y + 3, x, tail.GetBottom() - 2);
}

void drawInput(Graphics& graphics, const std::wstring& preedit, size_t caretIndex, const Font& font,
               const RectF& bounds, const StringFormat& format, const SolidBrush& ink, const PopupTheme& theme) {
    if (preedit.empty()) return;
    graphics.DrawString(preedit.c_str(), -1, &font, bounds, &format, &ink);
    drawCaret(graphics, preedit, caretIndex == std::wstring::npos ? preedit.size() : caretIndex, font, bounds, format,
              theme);
}

HBITMAP render(const std::wstring& title, size_t titleCaret, const std::wstring& hint, const View& view, WPARAM hover,
               float scale, int limit, const PopupTheme& theme, SIZE& size, std::wstring& label,
               std::vector<std::pair<RECT, WPARAM>>& targets) {
    auto target = [&](RectF box, WPARAM key) {
        targets.push_back({{LONG((box.X + shadow) * scale), LONG((box.Y + shadow) * scale),
                            LONG((box.GetRight() + shadow) * scale), LONG((box.GetBottom() + shadow) * scale)}, key});
    };
    Font body(L"Microsoft YaHei UI", 18, FontStyleRegular, UnitPixel);
    Font small(L"Microsoft YaHei UI", 14, FontStyleRegular, UnitPixel);
    Font pinyin(L"Segoe UI", 16, FontStyleRegular, UnitPixel);
    Font number(L"Segoe UI Semibold", 13, FontStyleRegular, UnitPixel);
    // MinGW caches GenericTypographic across GDI+ shutdown and TSF reactivation.
    StringFormat format(StringFormatFlagsNoFitBlackBox | StringFormatFlagsLineLimit | StringFormatFlagsNoClip);
    format.SetTrimming(StringTrimmingEllipsisCharacter);
    Bitmap sample(1, 1);
    Graphics metrics(&sample);
    metrics.SetTextRenderingHint(TextRenderingHintAntiAliasGridFit);
    metrics.ScaleTransform(scale, scale);
    auto measure = [&](const std::wstring& text, const Font& font, int width, bool trailing = false) {
        RectF bounds;
        StringFormat current(&format);
        if (trailing) current.SetFormatFlags(current.GetFormatFlags() | StringFormatFlagsMeasureTrailingSpaces);
        metrics.MeasureString(text.c_str(), -1, &font, RectF(0, 0, REAL(width), 0), &current, &bounds);
        return SIZE{LONG(std::ceil(bounds.Width)), LONG(std::ceil(bounds.Height))};
    };

    std::vector<Choice> choices;
    int naturalWidth = 2 * margin - gap;
    for (const auto& candidate : view.candidates) {
        auto word = wide(candidate);
        const int span = measure(word, body, 0).cx + digitWidth;
        choices.push_back({word, RectF(0, 0, REAL(span), rowHeight)});
        naturalWidth += span + gap;
    }
    // Tighten the side padding only when that keeps the entire page on one row.
    int inset = 10;
    if (!choices.empty()) {
        int room = (limit - naturalWidth) / (2 * int(choices.size()));
        if (room >= 6) inset = std::min(inset, room);
    }
    const int padding = margin + inset;
    const bool paging = view.previous || view.next;
    const int arrows = paging ? 60 : 0;
    const int available = limit - 2 * padding;
    const int inputWidth = available - arrows - 6;
    const auto preedit = wide(view.preedit);
    auto caret = view.caret;
    if (caret != std::string::npos) caret = wide(view.preedit.substr(0, caret)).size();
    const bool hasTitle = !title.empty() || titleCaret != std::wstring::npos;
    const auto heading =
        hasTitle ? measure(title.empty() ? L" " : title, body, available, titleCaret != std::wstring::npos) : SIZE{};
    const auto help = measure(hint, small, available);
    auto note = wide(view.hint);
    auto noteSize = measure(note, small, inputWidth);
    const auto input = measure(preedit, pinyin, inputWidth);
    const PopupHeaderLayout header = computePopupHeaderLayout({
        int(heading.cx) + (titleCaret != std::wstring::npos ? 6 : 0),
        int(help.cx),
        int(input.cx),
        int(noteSize.cx),
        !note.empty(),
        padding,
        arrows,
        limit,
    });
    const bool inlineNote = header.inlineNote;
    int width = header.width;
    int y = 9;
    const int titleY = y;
    if (hasTitle) y += heading.cy + 3;
    const int hintY = y;
    if (!hint.empty()) y += help.cy + 3;
    const int inputY = y;
    if (!preedit.empty()) y += input.cy + 8;
    if (!note.empty() && !inlineNote) y += noteSize.cy + 4;
    label = L"  " + title;
    if (!hint.empty()) label += L"\r\n  " + hint;
    if (!preedit.empty()) label += (title.empty() && hint.empty() ? L"" : L"\r\n  ") + preedit;

    if (!note.empty()) label += L"    " + note;
    if (view.highlighted) label += L"    选中 " + std::to_wstring(view.highlighted + 1);
    int x = margin;
    for (size_t i = 0; i < choices.size(); ++i) {
        auto& [word, box] = choices[i];
        int span = std::min(int(box.Width) + 2 * inset, limit - 2 * margin);
        int required = span;
        if (i + 2 == choices.size()) {
            int pair = span + gap + int(choices.back().box.Width) + 2 * inset;
            if (pair <= limit - 2 * margin) required = pair;
        }
        if (x > margin && x + required > limit - margin) {
            x = margin;
            y += rowHeight + gap;
        }
        box = RectF(REAL(x), REAL(y), REAL(span), rowHeight);
        label += L"    " + std::to_wstring(i + 1) + L" " + word;
        width = std::max(width, x + span + margin);
        x += span + gap;
    }
    if (view.previous) label += L"    ‹";
    if (view.next) label += L"    ›";
    int height = y + (choices.empty() ? 5 : rowHeight + margin);
    size = {LONG(std::ceil((width + 2 * shadow) * scale)), LONG(std::ceil((height + 2 * shadow) * scale))};
    Bitmap frame(size.cx, size.cy, PixelFormat32bppPARGB);
    Graphics graphics(&frame);
    graphics.SetSmoothingMode(SmoothingModeAntiAlias);
    graphics.SetTextRenderingHint(TextRenderingHintAntiAliasGridFit);
    graphics.ScaleTransform(scale, scale);
    graphics.TranslateTransform(shadow, shadow);
    if (theme.drawShadow) {
        for (int blur = 7; blur >= 1; --blur) {
            rounded(graphics, RectF(-blur, 2 - blur, width + 2 * blur, height + 2 * blur),
                    12 + blur, Color(9 - blur, theme.shadowColor.r, theme.shadowColor.g, theme.shadowColor.b));
        }
    }
    rounded(graphics, RectF(0, 0, REAL(width), REAL(height)), 12, toGdiplusColor(theme.cardFill),
            toGdiplusColor(theme.cardBorder), theme.drawShadow ? 1.0f : 2.0f);
    SolidBrush ink(toGdiplusColor(theme.ink)), muted(toGdiplusColor(theme.muted)), accent(toGdiplusColor(theme.accent));
    if (hasTitle) {
        RectF titleBox(padding, titleY, available, heading.cy);
        if (!title.empty()) graphics.DrawString(title.c_str(), -1, &body, titleBox, &format, &ink);
        drawCaret(graphics, title, titleCaret, body, titleBox, format, theme);
    }
    if (!hint.empty()) graphics.DrawString(hint.c_str(), -1, &small,
        RectF(padding, hintY, available, help.cy), &format, &muted);
    if (!note.empty()) {
        int noteX = inlineNote ? padding + input.cx + 16 : padding;
        int noteY = inlineNote ? inputY + 1 : inputY + input.cy + 3;
        int noteWidth = std::max(0, std::min(int(noteSize.cx) + 2, width - noteX - padding));
        graphics.DrawString(note.c_str(), -1, &small, RectF(noteX, noteY, noteWidth, noteSize.cy + 1),
                            &format, &accent);
    }
    drawInput(graphics, preedit, caret, pinyin, RectF(padding, inputY, inputWidth, input.cy), format, ink, theme);
    if (paging) {
        auto arrow = [&](int x, int direction, bool enabled) {
            int center = inputY + 11;
            WPARAM key = direction < 0 ? VK_PRIOR : VK_NEXT;
            RectF hit(x + direction * 2 - 13, center - 13, 26, 26);
            if (enabled) target(hit, key);
            const bool isHovered = enabled && key == hover;
            if (isHovered) {
                const bool hasBorder = theme.hoverBorderStyle != PopupBorderStyle::none;
                const RectF pill = hasBorder ? RectF(hit.X + 1.0f, hit.Y + 1.0f, hit.Width - 2.0f, hit.Height - 2.0f)
                                             : hit;
                rounded(graphics, pill, hasBorder ? 6.0f : 7.0f, toGdiplusColor(theme.hoverFill),
                        toGdiplusColor(theme.hoverBorder), hasBorder ? 2.0f : 0.0f, theme.hoverBorderStyle);
            }
            const PopupColor arrowColor =
                !enabled ? theme.arrowDisabled : (isHovered ? theme.arrowHover : theme.arrowEnabled);
            Pen pen(toGdiplusColor(arrowColor), 1.6f);
            const Point points[] = {{x, center - 4}, {x + 4 * direction, center}, {x, center + 4}};
            graphics.DrawLines(&pen, points, 3);
        };
        arrow(width - padding - 29, -1, view.previous);
        arrow(width - padding - 5, 1, view.next);
    }
    format.SetLineAlignment(StringAlignmentCenter);
    format.SetFormatFlags(format.GetFormatFlags() | StringFormatFlagsNoWrap);
    for (size_t i = 0; i < choices.size(); ++i) {
        const auto& [word, box] = choices[i];
        target(box, VK_NUMPAD1 + i);
        const bool selected = i == view.highlighted;
        const bool hovered = hover == VK_NUMPAD1 + i;
        const PopupItemVisual visual = resolveCandidateVisual(theme, selected, hovered);
        if (visual.hasFill || visual.borderStyle != PopupBorderStyle::none) {
            const bool hasBorder = visual.borderStyle != PopupBorderStyle::none;
            const RectF pill =
                hasBorder ? RectF(box.X + 1.0f, box.Y + 1.0f, box.Width - 2.0f, box.Height - 2.0f) : box;
            rounded(graphics, pill, hasBorder ? 7.0f : 8.0f,
                    visual.hasFill ? toGdiplusColor(visual.fill) : Color(0u), toGdiplusColor(visual.border),
                    visual.borderWidth, visual.borderStyle);
        }
        SolidBrush digitBrush(toGdiplusColor(visual.digit));
        SolidBrush textBrush(toGdiplusColor(visual.text));
        RectF digit(box.X + inset, box.Y, digitWidth, rowHeight);
        graphics.DrawString(std::to_wstring(i + 1).c_str(), -1, &number, digit, &format, &digitBrush);
        RectF text(digit.GetRight(), box.Y, box.Width - 2 * inset - digitWidth, rowHeight);
        graphics.DrawString(word.c_str(), -1, &body, text, &format, &textBrush);
        if (visual.underline && text.Width > 0) {
            Pen underline(toGdiplusColor(visual.text), 1.5f);
            const REAL underlineY = box.GetBottom() - 6.0f;
            graphics.DrawLine(&underline, text.X, underlineY, text.GetRight(), underlineY);
        }
    }
    HBITMAP bitmap = nullptr;
    frame.GetHBITMAP(Color(0u), &bitmap);
    return bitmap;
}
}  // namespace

Editor::~Editor() {
    flush();
    if (worker_) CloseHandle(worker_);
    if (habits_) CloseHandle(habits_);
    if (popup_) DestroyWindow(popup_);
    if (frame_) DeleteObject(frame_);
    if (graphics_) Gdiplus::GdiplusShutdown(graphics_);
}

void Editor::flush() {
    if (popup_) KillTimer(popup_, flushTimer);
    if (runtime_) runtime_->flushLedger();
}

void Editor::updateFlushTimer() {
    if (!popup_ || !runtime_) return;
    if (runtime_->hasPendingLedger()) {
        SetTimer(popup_, flushTimer, flushDelayMs, nullptr);
    } else {
        KillTimer(popup_, flushTimer);
    }
}

void Editor::toggleLanguage() {
    reset();
    if (!engine_->setEnglishMode(!englishMode())) return;
    display(englishMode() ? L"英  English" : L"中  中文拼音", {}, std::wstring::npos, true);
    if (popup_) SetTimer(popup_, languageTimer, 950, nullptr);
}

void Editor::loseFocus() {
    if (blur) blur();
    else reset();
}

LRESULT CALLBACK Editor::popupMessage(HWND window, UINT message, WPARAM w, LPARAM l, UINT_PTR, DWORD_PTR data) {
    auto editor = reinterpret_cast<Editor*>(data);
    if (message == WM_MOUSEACTIVATE) return MA_NOACTIVATE;
    if (message == WM_TIMER && w == flushTimer) {
        editor->flush();
        return 0;
    }
    if (message == WM_TIMER && w == languageTimer) {
        if (editor->status_ == L"英  English" || editor->status_ == L"中  中文拼音") editor->display();
        return 0;
    }
    if (message == WM_TIMER && w == focusTimer) {
        const PopupGeometry before{toLayoutRect(editor->caret), editor->caret_clipped, toLayoutRect(editor->screen)};
        const bool stillFocused = editor->track_focus_ && editor->focused && editor->focused();
        const PopupGeometry after{toLayoutRect(editor->caret), editor->caret_clipped, toLayoutRect(editor->screen)};
        switch (resolveFocusTickAction(editor->track_focus_, stillFocused, before, after)) {
            case FocusTickAction::ignore:
            case FocusTickAction::keep:
                break;
            case FocusTickAction::redraw:
                editor->draw();
                break;
            case FocusTickAction::cancel:
                editor->loseFocus();
                break;
        }
        return 0;
    }
    if (message == WM_NCDESTROY) {
        editor->popup_ = nullptr;
        editor->theme_dirty_ = true;
    }
    if (message == WM_SETTINGCHANGE || message == WM_THEMECHANGED || message == WM_SYSCOLORCHANGE) {
        editor->theme_dirty_ = true;
        if (IsWindowVisible(window)) editor->draw(false);
        return DefSubclassProc(window, message, w, l);
    }
    if (message == WM_CAPTURECHANGED) editor->pressed_ = 0;
    if (message == WM_MOUSEWHEEL && IsWindowVisible(window) && editor->composing()) {
        if (!editor->focused()) {
            editor->loseFocus();
            return 0;
        }
        if (!editor->view_.previous && !editor->view_.next) return 0;
        editor->wheel_ += GET_WHEEL_DELTA_WPARAM(w);
        while (std::abs(editor->wheel_) >= WHEEL_DELTA) {
            bool previous = editor->wheel_ > 0;
            editor->wheel_ += previous ? -WHEEL_DELTA : WHEEL_DELTA;
            editor->click(previous ? VK_PRIOR : VK_NEXT);
        }
        return 0;
    }
    if (message == WM_SETCURSOR && LOWORD(l) == HTCLIENT && IsWindowVisible(window)) {
        POINT point{};
        WPARAM hit = 0;
        if (GetCursorPos(&point) && ScreenToClient(window, &point)) {
            hit = hitTarget(editor->targets_, point);
        }
        SetCursor(LoadCursorW(nullptr, hit ? IDC_HAND : IDC_ARROW));
        return TRUE;
    }
    if ((message == WM_LBUTTONDOWN || message == WM_LBUTTONDBLCLK || message == WM_LBUTTONUP ||
         message == WM_MOUSEMOVE || message == WM_MOUSELEAVE) && IsWindowVisible(window)) {
        POINT point{short(LOWORD(l)), short(HIWORD(l))};
        WPARAM hit = message == WM_MOUSELEAVE ? 0 : hitTarget(editor->targets_, point);
        if (message == WM_LBUTTONDOWN || message == WM_LBUTTONDBLCLK) {
            if (hit) {
                editor->pressed_ = hit;
                SetCapture(window);
            }
        } else if (message == WM_LBUTTONUP) {
            bool select = hit && hit == editor->pressed_;
            editor->pressed_ = 0;
            if (GetCapture() == window) ReleaseCapture();
            if (!editor->focused()) editor->loseFocus();
            else if (select) editor->click(hit);
        } else if (hit != editor->hover_) {
            if (hit) {
                TRACKMOUSEEVENT track{sizeof(track), TME_LEAVE, window, 0};
                TrackMouseEvent(&track);
            }
            editor->hover_ = hit;
            editor->draw(false);
        }
        return 0;
    }
    if (message != WM_PRINTCLIENT) return DefSubclassProc(window, message, w, l);
    auto bitmap = editor->frame_;
    if (!bitmap) return 0;
    RECT rect{};
    GetClientRect(window, &rect);
    HDC source = CreateCompatibleDC(nullptr);
    auto old = SelectObject(source, bitmap);
    AlphaBlend(reinterpret_cast<HDC>(w), 0, 0, rect.right, rect.bottom, source, 0, 0, rect.right, rect.bottom,
               {AC_SRC_OVER, 0, 255, AC_SRC_ALPHA});
    SelectObject(source, old);
    DeleteDC(source);
    return 0;
}

void Editor::display(const std::wstring& status, const std::wstring& hint, std::size_t caret, bool transient) {
    if (popup_) KillTimer(popup_, languageTimer);
    status_ = status;
    hint_ = hint;
    status_caret_ = caret;
    pressed_ = 0;
    if (popup_ && GetCapture() == popup_) ReleaseCapture();
    const bool visible = composing() || !status.empty() || caret != std::wstring::npos;
    if (!visible) {
        track_focus_ = false;
        hover_ = 0;
        anchor_ = {};
        has_anchor_ = false;
        wheel_ = 0;
        if (popup_) {
            KillTimer(popup_, focusTimer);
            ShowWindow(popup_, SW_HIDE);
            SetWindowTextW(popup_, L"");
        }
        if (frame_) {
            DeleteObject(frame_);
            frame_ = nullptr;
        }
        return;
    }
    if (!text_.empty()) hover_ = 0;
    track_focus_ = shouldTrackPopupFocus(visible, transient);
    draw();
    if (popup_) {
        if (track_focus_) SetTimer(popup_, focusTimer, 150, nullptr);
        else KillTimer(popup_, focusTimer);
    }
}

void Editor::refreshTheme() {
    theme_ = queryPopupTheme();
    theme_dirty_ = false;
}

void Editor::draw(bool raise) {
    // A browser or custom editor can expose a TSF caret without a Win32 caret.
    HWND field = GetFocus();
    RECT win32Caret{};
    GUITHREADINFO info{};
    info.cbSize = sizeof(info);
    if (GetGUIThreadInfo(GetCurrentThreadId(), &info) && info.hwndCaret &&
        info.rcCaret.right >= info.rcCaret.left && info.rcCaret.bottom > info.rcCaret.top) {
        win32Caret = info.rcCaret;
        MapWindowPoints(info.hwndCaret, nullptr, reinterpret_cast<POINT*>(&win32Caret), 2);
    }
    RECT windowRect{};
    HWND fallbackWindow = field ? field : GetForegroundWindow();
    if (fallbackWindow && !GetWindowRect(fallbackWindow, &windowRect)) {
        windowRect = {};
    }
    POINT cursorPos{};
    const bool hasCursorPos = GetCursorPos(&cursorPos) != FALSE;
    const AnchorProbe probe = selectAnchorProbe({
        toLayoutRect(caret),
        caret_clipped,
        toLayoutRect(win32Caret),
        has_anchor_,
        {anchor_.x, anchor_.y},
        toLayoutRect(screen),
        toLayoutRect(windowRect),
        hasCursorPos,
        {cursorPos.x, cursorPos.y},
    });
    HMONITOR monitorHandle = nullptr;
    if (probe.lockMonitorToHost) {
        if (validAreaRect(toLayoutRect(screen))) {
            monitorHandle = MonitorFromRect(&screen, MONITOR_DEFAULTTONEAREST);
        } else if (fallbackWindow) {
            monitorHandle = MonitorFromWindow(fallbackWindow, MONITOR_DEFAULTTONEAREST);
        } else {
            monitorHandle = MonitorFromPoint(POINT{0, 0}, MONITOR_DEFAULTTOPRIMARY);
        }
    } else {
        const POINT probePoint{probe.point.x, probe.point.y};
        monitorHandle = MonitorFromPoint(
            probePoint, probe.hasProbePoint ? MONITOR_DEFAULTTONEAREST : MONITOR_DEFAULTTOPRIMARY);
    }
    MONITORINFO monitor{};
    monitor.cbSize = sizeof(monitor);
    if (!monitorHandle || !GetMonitorInfoW(monitorHandle, &monitor)) return;
    const RECT& area = monitor.rcWork;
    const LayoutRect work = toLayoutRect(area);
    const ResolvedAnchor resolved = resolveAnchorInWorkArea(probe, work);
    const POINT anchor{resolved.anchor.x, resolved.anchor.y};
    if (resolved.rememberAnchor) {
        anchor_ = anchor;
        has_anchor_ = true;
    }
    if (!graphics_) {
        Gdiplus::GdiplusStartupInput startup;
        if (Gdiplus::GdiplusStartup(&graphics_, &startup, nullptr) != Gdiplus::Ok) return;
    }
    const bool wasVisible = popup_ && IsWindowVisible(popup_);
    if (!popup_) {
        popup_ = CreateWindowExW(WS_EX_TOPMOST | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE | WS_EX_LAYERED,
                                 L"STATIC", L"", WS_POPUP | SS_NOPREFIX | SS_NOTIFY, anchor.x, anchor.y, 0, 0,
                                 nullptr, nullptr, nullptr, nullptr);
        if (!popup_) return;
        if (!SetWindowSubclass(popup_, popupMessage, 1, reinterpret_cast<DWORD_PTR>(this))) {
            DestroyWindow(popup_);
            popup_ = nullptr;
            return;
        }
        theme_dirty_ = true;
    }
    if (theme_dirty_ || !wasVisible) refreshTheme();
    const float scale = dpiScale(queryPopupDpi(monitorHandle, field, popup_));
    const int limit = popupLayoutLimit(work, scale, shadow);
    std::wstring label;
    SIZE size{};
    auto renderPopup = [&](WPARAM hover) {
        targets_.clear();
        auto frame =
            text_.empty()
                ? render(status_, status_caret_, hint_, view_, hover, scale, limit, theme_, size, label, targets_)
                : render(wide(text_), std::wstring::npos, L"上屏失败    空格重试    Esc 取消", {}, 0, scale, limit,
                         theme_, size, label, targets_);
        size.cx = std::min(size.cx, area.right - area.left);
        size.cy = std::min(size.cy, area.bottom - area.top);
        return frame;
    };
    auto bitmap = renderPopup(hover_);
    if (!bitmap) {
        hover_ = 0;
        ShowWindow(popup_, SW_HIDE);
        return;
    }
    const LayoutPoint originPoint =
        computePopupOrigin(resolved.anchor, resolved.caretHeight, size.cx, size.cy, work, scale, shadow);
    POINT target{originPoint.x, originPoint.y};
    if (raise) {
        WPARAM nextHover = 0;
        if (text_.empty() && hasCursorPos) {
            POINT client{cursorPos.x - target.x, cursorPos.y - target.y};
            if (client.x >= 0 && client.x < size.cx && client.y >= 0 && client.y < size.cy) {
                nextHover = hitTarget(targets_, client);
            }
        }
        if (nextHover != hover_) {
            hover_ = nextHover;
            DeleteObject(bitmap);
            bitmap = renderPopup(hover_);
            if (!bitmap) {
                hover_ = 0;
                ShowWindow(popup_, SW_HIDE);
                return;
            }
        }
    }
    HDC source = CreateCompatibleDC(nullptr);
    auto old = SelectObject(source, bitmap);
    POINT origin{};
    BLENDFUNCTION blend{AC_SRC_OVER, 0, 255, AC_SRC_ALPHA};
    BOOL updated = UpdateLayeredWindow(popup_, nullptr, &target, &size, source, &origin, 0, &blend, ULW_ALPHA);
    SelectObject(source, old);
    DeleteDC(source);
    if (frame_) DeleteObject(frame_);
    frame_ = bitmap;
    SetWindowTextW(popup_, label.c_str());
    if (!updated) {
        hover_ = 0;
        ShowWindow(popup_, SW_HIDE);
    } else {
        if (raise || !IsWindowVisible(popup_)) {
            SetWindowPos(popup_, HWND_TOPMOST, 0, 0, 0, 0, SWP_NOACTIVATE | SWP_NOMOVE | SWP_NOSIZE | SWP_SHOWWINDOW);
        }
        if (raise && hover_) {
            TRACKMOUSEEVENT track{sizeof(track), TME_LEAVE, popup_, 0};
            TrackMouseEvent(&track);
        }
    }
}
}  // namespace jizhu
