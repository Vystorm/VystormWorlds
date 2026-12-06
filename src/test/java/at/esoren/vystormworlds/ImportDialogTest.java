package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import Vystorm.vystorm_core.compat.dialog.DialogRequest;
import Vystorm.vystorm_core.compat.dialog.DialogResponseView;
import Vystorm.vystorm_core.lang.Lang;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ImportDialogTest {
    @Test void submitConfirmsEditedOptionsAndBothExitPathsReturnToTheFolderPage() {
        var plugin = TestCore.worlds();
        when(plugin.dialogs()).thenReturn(mock(Vystorm.vystorm_core.compat.dialog.DialogInterface.class));
        var player = mock(Player.class);
        var menu = mock(WorldMenu.class);
        when(menu.may(player, "import")).thenReturn(true);
        var lang = mock(Lang.class);
        when(plugin.lang()).thenReturn(lang);
        when(lang.component(eq(player), anyString())).thenReturn(Component.text("Field"));
        when(plugin.defaultGroup()).thenReturn("default");
        var chests = spy(new PageChests(plugin, mock(Menus.class), menu));
        doNothing().when(chests).imports(player, 2);
        var folder = new WorldPaths.Candidate("farm", java.nio.file.Path.of("farm"), false, WorldKind.NORMAL);
        chests.importDialog(player, folder, 2);
        var dialogs = plugin.dialogs();
        var request = ArgumentCaptor.forClass(DialogRequest.class);
        verify(dialogs).open(eq(plugin.owner()), eq(player), request.capture());
        assertEquals(2, request.getValue().inputs().size());
        var response = mock(DialogResponseView.class);
        when(response.getText("type")).thenReturn("nether");
        when(response.getText("group")).thenReturn("miners");
        request.getValue().buttons().getFirst().action().accept(player, response);
        verify(menu, never()).importFolder(any(), anyString(), anyString(), anyString());
        var yes = ArgumentCaptor.forClass(Runnable.class);
        var no = ArgumentCaptor.forClass(Runnable.class);
        verify(dialogs).confirm(eq(plugin.owner()), eq(player), any(), any(), yes.capture(), no.capture(), any());
        yes.getValue().run();
        verify(menu).importFolder(player, "farm", "nether", "miners");
        no.getValue().run();
        request.getValue().cancel().run();
        verify(chests, times(3)).imports(player, 2);
    }
}
