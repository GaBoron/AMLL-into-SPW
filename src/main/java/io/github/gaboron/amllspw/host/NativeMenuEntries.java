package io.github.gaboron.amllspw.host;

import androidx.compose.runtime.Composer;
import androidx.compose.ui.Modifier;
import com.moriafly.salt.ui.popup.MenuEntry;
import com.moriafly.salt.ui.popup.PopupMenuScope;
import com.moriafly.salt.ui.popup.PopupMenuScopeKt;
import java.util.List;
import java.util.function.Supplier;
import kotlin.Unit;
import kotlin.jvm.functions.Function0;
import kotlin.jvm.functions.Function1;
import kotlin.jvm.functions.Function2;

/** Salt UI seals PopupMenuScope. Use its own builder to record entries before drawing our rows. */
final class NativeMenuEntries {
    record Row(
        Function2<Composer, Integer, Unit> text,
        Function2<Composer, Integer, Unit> icon,
        Function2<Composer, Integer, Unit> trailing,
        Modifier modifier,
        boolean enabled,
        Boolean checked,
        boolean closeOnClick,
        Function0<Unit> action,
        Supplier<List<Row>> children
    ) {}

    private NativeMenuEntries() {}

    static List<Row> read(Function1<? super PopupMenuScope, Unit> builder) {
        return PopupMenuScopeKt.buildMenuEntries(builder).stream().map(NativeMenuEntries::row).toList();
    }

    private static Row row(MenuEntry entry) {
        return switch (entry) {
            case MenuEntry.Action item -> new Row(item.getText(), item.getLeadingIcon(), item.getTrailingContent(),
                item.getRowModifier(), item.getEnabled(), item.getSelection() == null ? null : item.getSelection().getMarked(),
                item.getCloseOnClick(), item.getOnClick(), null);
            case MenuEntry.Submenu item -> new Row(item.getText(), item.getLeadingIcon(), null,
                item.getRowModifier(), item.getEnabled(), null, false, null, () -> read(item.getItems()));
            case MenuEntry.Divider ignored -> new Row(null, null, null, Modifier.Companion, false, null, false, null, null);
        };
    }
}
