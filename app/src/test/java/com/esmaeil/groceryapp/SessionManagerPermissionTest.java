package com.esmaeil.groceryapp;

import org.junit.Test;
import static org.junit.Assert.*;

public class SessionManagerPermissionTest {
    @Test public void ownerRetainsAllPermissions() {
        for (SessionManager.Permission permission : SessionManager.Permission.values()) {
            assertTrue(SessionManager.isAllowed(AppUser.ROLE_OWNER, permission));
        }
    }

    @Test public void managerCannotManageUsersBackupsOrWithdrawals() {
        assertFalse(SessionManager.isAllowed(AppUser.ROLE_MANAGER, SessionManager.Permission.MANAGE_USERS));
        assertFalse(SessionManager.isAllowed(AppUser.ROLE_MANAGER, SessionManager.Permission.MANAGE_BACKUPS));
        assertFalse(SessionManager.isAllowed(AppUser.ROLE_MANAGER, SessionManager.Permission.POST_WITHDRAWAL));
        assertTrue(SessionManager.isAllowed(AppUser.ROLE_MANAGER, SessionManager.Permission.POST_PURCHASE));
        assertTrue(SessionManager.isAllowed(AppUser.ROLE_MANAGER, SessionManager.Permission.REVERSE_PAYMENT));
    }

    @Test public void accountantCanPerformAccountingButNotAdministrationOrStockControl() {
        assertTrue(SessionManager.isAllowed(AppUser.ROLE_ACCOUNTANT, SessionManager.Permission.POST_PURCHASE));
        assertTrue(SessionManager.isAllowed(AppUser.ROLE_ACCOUNTANT, SessionManager.Permission.PAY_SUPPLIER));
        assertTrue(SessionManager.isAllowed(AppUser.ROLE_ACCOUNTANT, SessionManager.Permission.REVERSE_PAYMENT));
        assertTrue(SessionManager.isAllowed(AppUser.ROLE_ACCOUNTANT, SessionManager.Permission.VIEW_FINANCIAL_REPORTS));
        assertFalse(SessionManager.isAllowed(AppUser.ROLE_ACCOUNTANT, SessionManager.Permission.MANAGE_USERS));
        assertFalse(SessionManager.isAllowed(AppUser.ROLE_ACCOUNTANT, SessionManager.Permission.MANAGE_BACKUPS));
        assertFalse(SessionManager.isAllowed(AppUser.ROLE_ACCOUNTANT, SessionManager.Permission.MANAGE_INVENTORY));
    }

    @Test public void cashierAndSalesAreLimitedToTheirOperationalTasks() {
        assertTrue(SessionManager.isAllowed(AppUser.ROLE_CASHIER, SessionManager.Permission.POST_SALE));
        assertTrue(SessionManager.isAllowed(AppUser.ROLE_CASHIER, SessionManager.Permission.RECEIVE_PAYMENT));
        assertFalse(SessionManager.isAllowed(AppUser.ROLE_CASHIER, SessionManager.Permission.PAY_SUPPLIER));
        assertFalse(SessionManager.isAllowed(AppUser.ROLE_CASHIER, SessionManager.Permission.REVERSE_PAYMENT));
        assertTrue(SessionManager.isAllowed(AppUser.ROLE_SALES, SessionManager.Permission.POST_SALE));
        assertFalse(SessionManager.isAllowed(AppUser.ROLE_SALES, SessionManager.Permission.RECEIVE_PAYMENT));
        assertFalse(SessionManager.isAllowed(AppUser.ROLE_SALES, SessionManager.Permission.VIEW_FINANCIAL_REPORTS));
    }

    @Test public void settlementDiscountManagementIsRestrictedToOwnerAndManager() {
        assertTrue(SessionManager.isAllowed(AppUser.ROLE_OWNER,
                SessionManager.Permission.MANAGE_SETTLEMENT_DISCOUNT));
        assertTrue(SessionManager.isAllowed(AppUser.ROLE_MANAGER,
                SessionManager.Permission.MANAGE_SETTLEMENT_DISCOUNT));
        assertFalse(SessionManager.isAllowed(AppUser.ROLE_ACCOUNTANT,
                SessionManager.Permission.MANAGE_SETTLEMENT_DISCOUNT));
        assertFalse(SessionManager.isAllowed(AppUser.ROLE_CASHIER,
                SessionManager.Permission.MANAGE_SETTLEMENT_DISCOUNT));
    }

    @Test public void staffDoNotReceiveSettlementDiscountPermissionByRoleAlone() {
        assertFalse(SessionManager.isAllowed(AppUser.ROLE_ACCOUNTANT,
                SessionManager.Permission.SETTLEMENT_DISCOUNT));
        assertFalse(SessionManager.isAllowed(AppUser.ROLE_CASHIER,
                SessionManager.Permission.SETTLEMENT_DISCOUNT));
    }

    @Test public void financialReportsAreLimitedToOwnerManagerAndAccountant() {
        assertTrue(SessionManager.isAllowed(AppUser.ROLE_OWNER,
                SessionManager.Permission.VIEW_FINANCIAL_REPORTS));
        assertTrue(SessionManager.isAllowed(AppUser.ROLE_MANAGER,
                SessionManager.Permission.VIEW_FINANCIAL_REPORTS));
        assertTrue(SessionManager.isAllowed(AppUser.ROLE_ACCOUNTANT,
                SessionManager.Permission.VIEW_FINANCIAL_REPORTS));
        assertFalse(SessionManager.isAllowed(AppUser.ROLE_CASHIER,
                SessionManager.Permission.VIEW_FINANCIAL_REPORTS));
        assertFalse(SessionManager.isAllowed(AppUser.ROLE_SALES,
                SessionManager.Permission.VIEW_FINANCIAL_REPORTS));
        assertFalse(SessionManager.isAllowed(AppUser.ROLE_INVENTORY,
                SessionManager.Permission.VIEW_FINANCIAL_REPORTS));
    }

    @Test public void inventoryRoleCannotPostFinancialOperations() {
        assertTrue(SessionManager.isAllowed(AppUser.ROLE_INVENTORY, SessionManager.Permission.MANAGE_INVENTORY));
        assertFalse(SessionManager.isAllowed(AppUser.ROLE_INVENTORY, SessionManager.Permission.POST_SALE));
        assertFalse(SessionManager.isAllowed(AppUser.ROLE_INVENTORY, SessionManager.Permission.POST_PURCHASE));
        assertFalse(SessionManager.isAllowed(AppUser.ROLE_INVENTORY, SessionManager.Permission.VIEW_FINANCIAL_REPORTS));
    }
}
