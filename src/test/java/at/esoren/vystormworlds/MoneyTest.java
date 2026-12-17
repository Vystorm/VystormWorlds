package at.esoren.vystormworlds;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import Vystorm.vystorm_core.API;
import Vystorm.vystorm_core._integrations.vault.VaultInterface;
import org.junit.jupiter.api.Test;

/** Checks live economy availability and the fallback used without a Vault provider. */
class MoneyTest {
    @Test
    void givenAnInjectedHub_whenEconomyAvailabilityChanges_thenPricesFollowTheCurrentProvider() {
        API core = mock(API.class);
        VaultInterface vault = mock(VaultInterface.class);
        when(core.vault()).thenReturn(vault);
        when(vault.isEconomyAvailable()).thenReturn(false, true, false);
        when(vault.format(10)).thenReturn("10 coins");
        Money money = new Money(core);

        assertFalse(money.available());
        assertEquals("10 coins", money.format(10));
        assertEquals("10.00", money.format(10));
    }
}
