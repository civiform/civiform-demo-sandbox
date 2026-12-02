/**
 * Browser tests for the Sandbox Dashboard (/sandboxes).
 *
 * Mirrors CiviForm's browser-test/src/header.test.ts structure:
 * - test.describe() groups
 * - test.beforeEach() for navigation
 * - validateScreenshot() for visual regression
 * - validateAccessibility() for axe-core a11y
 * - test.step() for sub-steps
 * - page.waitForSelector() — never page.waitForTimeout()
 */

import {expect, Locator, Page} from '@playwright/test'
import {
  test,
  validateScreenshot,
  validateAccessibility,
  loginAsAdmin,
  resetTestState,
  tabWithinDialog,
} from '../support'

async function tabToElement(
  page: Page,
  target: Locator,
  maxTabs = 25,
): Promise<void> {
  for (let i = 0; i < maxTabs; i++) {
    if (await target.evaluate((el) => document.activeElement === el)) {
      return
    }
    await page.keyboard.press('Tab')
  }
  await expect(target).toBeFocused()
}

test.describe('Sandbox Dashboard', () => {
  test.beforeAll(async () => {
    await resetTestState()
  })

  test.beforeEach(async ({page}) => {
    await loginAsAdmin(page)
    await page.goto('/sandboxes')
    // Wait for the table to be present (InMemorySandboxService seeds at least 1 row)
    await page.waitForSelector('table')
  })

  // ── Visual regression ─────────────────────────────────────────────────────

  test('Dashboard renders correctly', async ({page}) => {
    await test.step('Take full-page screenshot', async () => {
      await validateScreenshot(page, 'dashboard')
    })
  })

  // ── Accessibility ─────────────────────────────────────────────────────────

  test('Dashboard passes accessibility audit', async ({page}) => {
    await validateAccessibility(page)
  })

  test('Delete button has aria-label referencing its civic entity', async ({
    page,
  }) => {
    const firstRow = page.locator('tbody tr').first()
    const cityName = (
      await firstRow.locator('th[scope="row"]').innerText()
    ).trim()
    const deleteButton = firstRow.getByRole('button', {
      name: `Delete ${cityName} sandbox`,
      exact: true,
    })
    await expect(deleteButton).toBeVisible()
    await expect(deleteButton).toHaveAttribute(
      'aria-label',
      `Delete ${cityName} sandbox`,
    )
  })

  // ── USWDS sortable borderless table ──────────────────────────────────────

  test('Table aligns with USWDS sortable borderless component', async ({
    page,
  }) => {
    const pageErrors: string[] = []
    page.on('pageerror', (err) => pageErrors.push(err.message))

    const table = page.getByRole('table', {name: 'Demo sandboxes'})
    await expect(table).toBeVisible()

    const scrollContainer = page.locator('.usa-table-container--scrollable')
    await expect(scrollContainer).toHaveAttribute('tabindex', '0')
    await expect(scrollContainer).toHaveCSS('border-radius', '8px')

    // Outer card must not clip the scrollable wrapper's focus outline (WCAG 2.4.7)
    const parentOverflow = await scrollContainer.evaluate(
      (el) => getComputedStyle(el.parentElement!).overflow,
    )
    expect(parentOverflow).not.toBe('hidden')

    // Flush inside card: zero top and bottom margins on container and table
    for (const locator of [scrollContainer, table]) {
      const margins = await locator.evaluate((el) => {
        const s = getComputedStyle(el)
        return {top: s.marginTop, bottom: s.marginBottom}
      })
      expect(margins).toEqual({top: '0px', bottom: '0px'})
    }

    const allHeaders = table.locator('thead th')
    await expect(allHeaders).toHaveCount(4)

    // Default unsorted state: no aria-sort, white fill across all 4 headers
    for (let i = 0; i < 4; i++) {
      const th = allHeaders.nth(i)
      await expect(th).not.toHaveAttribute('aria-sort')
      const bg = await th.evaluate((el) => getComputedStyle(el).backgroundColor)
      expect(bg).toBe('rgb(255, 255, 255)')
    }

    // Single USWDS sort button + SVG icon per sortable header (no duplicates)
    const sortableHeaders = table.locator('thead th[data-sortable]')
    await expect(sortableHeaders).toHaveCount(3)
    for (let i = 0; i < 3; i++) {
      const th = sortableHeaders.nth(i)
      await expect(th.locator('.usa-table__header__button')).toHaveCount(1)
      await expect(th.locator('svg')).toHaveCount(1)
    }

    // Row header semantics & font weights: active bold (700), deleted normal (400)
    const activeRowHeader = table
      .locator('tbody tr:not(:has([data-status="DELETED"])) th[scope="row"]')
      .first()
    await expect(activeRowHeader).toHaveCSS('font-weight', '700')
    const deletedRowHeader = table
      .locator('tbody tr:has([data-status="DELETED"]) th[scope="row"]')
      .first()
    await expect(deletedRowHeader).toHaveCSS('font-weight', '400')

    const civicHeader = sortableHeaders.nth(0)
    const statusHeader = sortableHeaders.nth(1)
    const daysHeader = sortableHeaders.nth(2)
    const announcementRegion = page.locator(
      '.usa-table__announcement-region[aria-live="polite"]',
    )

    const rowHeaders = table.locator('tbody th[scope="row"]')

    await test.step('Sorting Civic entity applies USWDS light blue only to that column', async () => {
      const civicSortButton = civicHeader.locator('.usa-table__header__button')
      await civicSortButton.click()
      await expect(civicSortButton).toHaveCSS('outline-offset', '-4px')
      await expect(civicHeader).toHaveAttribute('aria-sort', 'ascending')
      await expect(rowHeaders).toHaveText(['Burlington, VT', 'Springfield, IL'])
      await expect(civicHeader).toHaveCSS(
        'background-color',
        'rgb(151, 212, 234)',
      )
      await expect(civicHeader).toHaveCSS('color', 'rgb(27, 27, 27)')

      await expect(statusHeader).not.toHaveAttribute('aria-sort')
      await expect(statusHeader).toHaveCSS(
        'background-color',
        'rgb(255, 255, 255)',
      )
      await expect(daysHeader).not.toHaveAttribute('aria-sort')
      await expect(daysHeader).toHaveCSS(
        'background-color',
        'rgb(255, 255, 255)',
      )

      const activeSortCells = table.locator('tbody th[data-sort-active]')
      await expect(activeSortCells).toHaveCount(2)
      await expect(activeSortCells.first()).toHaveCSS(
        'background-color',
        'rgb(225, 243, 248)',
      )
      await expect(announcementRegion).toContainText(
        /Demo sandboxes.*Civic entity.*ascending/i,
      )
      // Exclude pre-existing out-of-scope violation: footer h3 order
      await validateAccessibility(page, ['footer'])
    })

    await test.step('Clicking Civic entity again toggles to descending', async () => {
      await civicHeader.locator('.usa-table__header__button').click()
      await expect(civicHeader).toHaveAttribute('aria-sort', 'descending')
      await expect(rowHeaders).toHaveText(['Springfield, IL', 'Burlington, VT'])
      await expect(announcementRegion).toContainText(
        /Demo sandboxes.*Civic entity.*descending/i,
      )
    })

    await test.step('Sorting Days remaining moves active highlight exclusively to that column', async () => {
      await daysHeader.locator('.usa-table__header__button').click()
      await expect(daysHeader).toHaveAttribute('aria-sort', 'ascending')
      await expect(rowHeaders).toHaveText(['Springfield, IL', 'Burlington, VT'])
      await expect(daysHeader).toHaveCSS(
        'background-color',
        'rgb(151, 212, 234)',
      )
      await expect(civicHeader).not.toHaveAttribute('aria-sort')
      await expect(civicHeader).toHaveCSS(
        'background-color',
        'rgb(255, 255, 255)',
      )
      const activeSortCells = table.locator('tbody td[data-sort-active]')
      await expect(activeSortCells).toHaveCount(2)
      await expect(activeSortCells.first()).toHaveCSS(
        'background-color',
        'rgb(225, 243, 248)',
      )
      await expect(announcementRegion).toContainText(
        /Demo sandboxes.*Days remaining.*ascending/i,
      )

      await daysHeader.locator('.usa-table__header__button').click()
      await expect(daysHeader).toHaveAttribute('aria-sort', 'descending')
      await expect(rowHeaders).toHaveText(['Burlington, VT', 'Springfield, IL'])
    })

    expect(pageErrors).toEqual([])
  })

  // ── Content assertions ────────────────────────────────────────────────────

  test('Options button opens modal with Extend, Re-provision, and Edit actions', async ({
    page,
  }) => {
    const firstRow = page.locator('tbody tr').first()
    const firstRowCity = (
      await firstRow.locator('th[scope="row"]').innerText()
    ).trim()
    const optionsButton = firstRow.getByRole('button', {name: /^options$/i})
    await expect(optionsButton).toBeVisible()

    await test.step('Click Options button to open Options modal', async () => {
      await optionsButton.click()
      const optionsModal = page.locator('#options-modal')
      await expect(optionsModal.locator('.usa-modal__content')).toBeVisible()
      await expect(
        optionsModal.getByRole('button', {name: /extend/i}),
      ).toBeVisible()
      await expect(
        optionsModal.getByRole('button', {name: /re-provision/i}),
      ).toBeVisible()
      await expect(
        optionsModal.getByRole('button', {name: /edit/i}),
      ).toBeVisible()
      await validateAccessibility(page, ['table', 'footer'])
    })

    await test.step('Click Edit option to open Edit Sandbox Settings modal', async () => {
      await page
        .locator('#options-modal')
        .getByRole('button', {name: /edit/i})
        .click()
      const editModal = page.locator('#edit-modal')
      await expect(editModal.locator('.usa-modal__content')).toBeVisible()
      await expect(page.locator('#edit-cityName')).toHaveValue(firstRowCity)
      await expect(page.locator('#edit-expirationDate')).not.toHaveValue('')
      await expect(page.locator('#edit-civiformVersion')).not.toHaveValue('')
      await expect(page.locator('#edit-past-expiration-warning')).toBeHidden()
      await validateAccessibility(page, ['table', 'footer'])
    })

    await test.step('Entering a past expiration date shows deletion warning', async () => {
      await page.locator('#edit-expirationDate').fill('2020-01-01')
      await expect(page.locator('#edit-past-expiration-warning')).toBeVisible()
      await expect(page.locator('#edit-past-expiration-warning')).toContainText(
        /expired/i,
      )
      await validateAccessibility(page, ['table', 'footer'])
    })
  })

  // ── Modal keyboard focus management & focus trap ─────────────────────────

  test('Details modal steals focus to close button and traps Tab traversal', async ({
    page,
  }) => {
    const firstRow = page.locator('tbody tr').first()
    const detailsButton = firstRow.getByRole('button', {name: /^details$/i})
    const infoModal = page.locator('#info-modal')
    const closeButton = infoModal.locator('.usa-modal__close')

    await test.step('Tab to Details button and press Enter to open modal', async () => {
      await tabToElement(page, detailsButton)
      await expect(detailsButton).toBeFocused()
      await page.keyboard.press('Enter')
      await expect(infoModal.locator('.usa-modal__content')).toBeVisible()
      await expect(closeButton).toBeFocused()
      await validateAccessibility(page, ['table', 'footer'])
    })

    await test.step('Tab circulates strictly within Details modal without escaping to background UI', async () => {
      const expectedCycle = [
        infoModal.locator('#info-url'),
        infoModal.getByRole('button', {name: /^copy$/i}).first(),
        infoModal.locator('#info-pin'),
        infoModal.getByRole('button', {name: /toggle password visibility/i}),
        infoModal.getByRole('button', {name: /^copy$/i}).nth(1),
        infoModal.locator('#info-ga-id'),
        infoModal.locator('#copy-all-btn'),
        closeButton,
        infoModal.locator('#info-url'),
      ]

      for (const expectedTarget of expectedCycle) {
        await tabWithinDialog(page, '#info-modal', 'Tab')
        await expect(expectedTarget).toBeFocused()
      }

      // Reverse traversal with Shift+Tab wraps back to close button and Copy All
      await tabWithinDialog(page, '#info-modal', 'Shift+Tab')
      await expect(closeButton).toBeFocused()
      await tabWithinDialog(page, '#info-modal', 'Shift+Tab')
      await expect(infoModal.locator('#copy-all-btn')).toBeFocused()

      // Background controls are natively inert and cannot steal focus while dialog is open
      await firstRow
        .getByRole('button', {name: /^options$/i})
        .evaluate((el: HTMLElement) => el.focus())
      await expect(infoModal.locator('#copy-all-btn')).toBeFocused()
    })

    await test.step('Dismissing modal via Escape and backdrop click restores focus to Details button', async () => {
      await page.keyboard.press('Escape')
      await expect(infoModal.locator('.usa-modal__content')).not.toBeVisible()
      await expect(detailsButton).toBeFocused()

      // Re-open and dismiss by clicking the dialog backdrop
      await page.keyboard.press('Enter')
      await expect(closeButton).toBeFocused()
      await page.mouse.click(5, 5)
      await expect(infoModal.locator('.usa-modal__content')).not.toBeVisible()
      await expect(detailsButton).toBeFocused()
    })
  })

  test('Options, Extend, Re-provision, Edit, and Delete modals manage and trap focus', async ({
    page,
  }) => {
    const firstRow = page.locator('tbody tr').first()
    const optionsButton = firstRow.getByRole('button', {name: /^options$/i})
    const deleteButton = firstRow.getByRole('button', {name: /delete/i})

    await test.step('Options modal focuses close button and traps Tab traversal', async () => {
      await tabToElement(page, optionsButton)
      await page.keyboard.press('Enter')
      const optionsModal = page.locator('#options-modal')
      const optionsClose = optionsModal.locator('.usa-modal__close')
      await expect(optionsClose).toBeFocused()

      const optionsCycle = [
        optionsModal.getByRole('button', {name: /^extend$/i}),
        optionsModal.getByRole('button', {name: /^re-provision$/i}),
        optionsModal.getByRole('button', {name: /^edit$/i}),
        optionsModal.getByRole('button', {name: /^cancel$/i}),
        optionsClose,
        optionsModal.getByRole('button', {name: /^extend$/i}),
      ]
      for (const target of optionsCycle) {
        await tabWithinDialog(page, '#options-modal', 'Tab')
        await expect(target).toBeFocused()
      }
    })

    await test.step('Selecting Extend moves focus to Extend modal close button and traps focus', async () => {
      // Currently focused on Extend button inside options-modal
      await page.keyboard.press('Enter')
      const extendModal = page.locator('#extend-modal')
      const extendClose = extendModal.locator('.usa-modal__close')
      await expect(extendClose).toBeFocused()

      const extendCycle = [
        extendModal.locator('#extend-days'),
        extendModal.getByRole('button', {name: /extend & re-provision/i}),
        extendModal.getByRole('button', {name: /^cancel$/i}),
        extendClose,
      ]
      for (const target of extendCycle) {
        await tabWithinDialog(page, '#extend-modal', 'Tab')
        await expect(target).toBeFocused()
      }

      // Closing chained modal restores focus to original Options button on dashboard
      await page.keyboard.press('Enter')
      await expect(extendModal.locator('.usa-modal__content')).not.toBeVisible()
      await expect(optionsButton).toBeFocused()
    })

    await test.step('Selecting Re-provision traps focus and restores focus to Options button', async () => {
      await page.keyboard.press('Enter')
      await expect(
        page.locator('#options-modal .usa-modal__close'),
      ).toBeFocused()
      await page.keyboard.press('Tab') // Extend
      await page.keyboard.press('Tab') // Re-provision
      await page.keyboard.press('Enter')

      const reprovisionModal = page.locator('#reprovision-modal')
      const reprovisionClose = reprovisionModal.locator('.usa-modal__close')
      await expect(reprovisionClose).toBeFocused()

      const reprovisionCycle = [
        reprovisionModal.getByRole('button', {name: /^re-provision demo$/i}),
        reprovisionModal.getByRole('button', {name: /^cancel$/i}),
        reprovisionClose,
      ]
      for (const target of reprovisionCycle) {
        await tabWithinDialog(page, '#reprovision-modal', 'Tab')
        await expect(target).toBeFocused()
      }

      await page.keyboard.press('Escape')
      await expect(
        reprovisionModal.locator('.usa-modal__content'),
      ).not.toBeVisible()
      await expect(optionsButton).toBeFocused()
    })

    await test.step('Selecting Edit traps focus at both boundaries and restores focus to Options button', async () => {
      await page.keyboard.press('Enter')
      await expect(
        page.locator('#options-modal .usa-modal__close'),
      ).toBeFocused()
      await page.keyboard.press('Tab') // Extend
      await page.keyboard.press('Tab') // Re-provision
      await page.keyboard.press('Tab') // Edit
      await page.keyboard.press('Enter')

      const editModal = page.locator('#edit-modal')
      const editClose = editModal.locator('.usa-modal__close')
      await expect(editClose).toBeFocused()

      // Forward from close button -> cityName
      await tabWithinDialog(page, '#edit-modal', 'Tab')
      await expect(editModal.locator('#edit-cityName')).toBeFocused()

      // Backward from cityName -> close button -> wraps to Cancel (last control)
      await tabWithinDialog(page, '#edit-modal', 'Shift+Tab')
      await expect(editClose).toBeFocused()
      await tabWithinDialog(page, '#edit-modal', 'Shift+Tab')
      await expect(
        editModal.getByRole('button', {name: /^cancel$/i}),
      ).toBeFocused()

      await page.keyboard.press('Enter')
      await expect(editModal.locator('.usa-modal__content')).not.toBeVisible()
      await expect(optionsButton).toBeFocused()
    })

    await test.step('Delete modal focuses close button, traps Tab, and restores focus to Delete button', async () => {
      await tabToElement(page, deleteButton)
      await expect(deleteButton).toBeFocused()
      await page.keyboard.press('Enter')

      const deleteModal = page.locator('#delete-modal')
      const deleteClose = deleteModal.locator('.usa-modal__close')
      await expect(deleteClose).toBeFocused()
      await validateAccessibility(page, ['table', 'footer'])

      const deleteCycle = [
        deleteModal.getByRole('button', {name: /^delete demo$/i}),
        deleteModal.getByRole('button', {name: /^cancel$/i}),
        deleteClose,
        deleteModal.getByRole('button', {name: /^delete demo$/i}),
      ]
      for (const target of deleteCycle) {
        await tabWithinDialog(page, '#delete-modal', 'Tab')
        await expect(target).toBeFocused()
      }

      await page.keyboard.press('Escape')
      await expect(deleteModal.locator('.usa-modal__content')).not.toBeVisible()
      await expect(deleteButton).toBeFocused()
    })
  })

  // ── DELETED status tombstone ──────────────────────────────────────────────

  test('DELETED sandbox shows tombstone row without delete button', async ({
    page,
  }) => {
    // This test requires a DELETED sandbox in the list.
    // Skip if no DELETED row is present (seed data may not include one).
    const deletedRow = page.locator('tr:has([data-status="DELETED"])')
    await expect(deletedRow).toHaveCount(1)
    // DELETED row should NOT have a "Delete" action button
    await expect(
      deletedRow.getByRole('button', {name: /delete/i}),
    ).not.toBeVisible()
    // DELETED row should show a timestamp (e.g. "Deleted Oct 1, 2026")
    await expect(deletedRow.getByText(/deleted\s+[a-z]{3}/i)).toBeVisible()
    // DELETED row uses solid USWDS gray-5 (#f0f0f0) background without transparency
    await expect(deletedRow).toHaveCSS('opacity', '1')
    const cells = deletedRow.locator('th, td')
    const cellCount = await cells.count()
    expect(cellCount).toBe(4)
    for (let i = 0; i < cellCount; i++) {
      await expect(cells.nth(i)).toHaveCSS(
        'background-color',
        'rgb(240, 240, 240)',
      )
    }
    // DELETED status badge has transparent background, black text, and #c5c5c5 border
    const deletedBadge = deletedRow.locator('[data-status="DELETED"] .usa-tag')
    await expect(deletedBadge).toHaveCSS('background-color', 'rgba(0, 0, 0, 0)')
    await expect(deletedBadge).toHaveCSS('color', 'rgb(0, 0, 0)')
    await expect(deletedBadge).toHaveCSS('border', '1px solid rgb(197, 197, 197)')
  })
})
