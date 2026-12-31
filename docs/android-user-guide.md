# Tangible for Android — User Guide

Tangible is a personal collection tracker. The Android app gives you offline
access to your collections and lets you add items by scanning barcodes,
looking up ISBNs, or typing a title directly.

> For installation instructions see [android-install.md](android-install.md).

---

## First launch — connecting to your server

1. Open Tangible. You will see a **Login** screen.
2. Enter your **Server URL** (e.g. `https://tangible.example.com`).
3. Enter your **username** and **password**, then tap **Sign in**.
4. If your account uses two-factor sign-in, enter the 6-digit code from your
   authenticator app, or a backup code, and tap **Verify**. You have five
   minutes before you need to enter your password again.

If the app says the server requires two-factor sign-in, set it up in the web app
first, under **Settings → Security**, then sign in here.

The app validates the connection and saves the URL for future sessions. If
you see a "tangible.invalid" error, the URL field may be empty — go back and
re-enter it.

---

## Collections list

After signing in you land on the **Collections** screen. Collections are
shown as swipeable tabs across the top; the current tab's items are listed
beneath.

- **Pull down** to refresh the current tab's items from the server.
- Tap the **+** icon (top-right) to create a new collection.
- Swipe between tabs or tap a tab name to switch collections.

### Searching items in a tab

Each tab has an **inline search bar** above the item list. Tap it and type
to filter items by title. The filter is applied instantly in the current
tab's loaded items. Tap the **✕** (clear) button to reset the search.

### Item row actions

Every item row in the Collections tabs shows three icon buttons on the
right:

| Icon | Action |
|---|---|
| **Pencil** | Open the item in **edit mode** directly |
| **Shopping cart** | Put the item on the shopping list. **Copy** adds a separate entry to the list that belongs to the collection, or else to Groceries, or else to your first list. The app names the list before you confirm. **Move** marks the item as depleted, which puts it on every list. |
| **Trash** | Delete the item permanently (asks for confirmation) |

Tapping the item's **title / text area** (short tap) opens the item in
**view mode** first. **Long-pressing** anywhere on the row opens it
directly in **edit mode**, the same as tapping the pencil icon.

### Creating a collection

The wizard asks you to choose a **preset category** (Books, Music, Games,
etc.) or **Custom**. Pick one, then enter a name and optional description.
Collections with a preset category use context-aware field labels (e.g.
"Author" instead of "Creator" for books).

### Editing a collection

Open a collection, then tap the **pencil icon** in the top-right corner.
You can change the name and description. Only the **owner** of the collection
sees this button and the one to delete the collection.

---

## Collection detail — list and grid views

Inside a collection you see all its items.

- Tap the **grid/list toggle** in the toolbar to switch between a 2-column
  photo card grid and the compact list view.
- **Pull down** to refresh items from the server.
- Tap the **🔍 search bar** and type to filter items by title (searches the
  server).
- If items span multiple categories, **filter chips** appear above the
  search bar. Tap a chip to show only items in that category.
- If an item is a container / kit with children, the list/card can show the
  **effective rolled-up value** of its nested contents.

### Bulk actions (Android)

In collection detail, use the checkboxes on list rows or grid cards to
select multiple items. The bulk action strip supports:

- **Depleted / In stock**
- **Wanted / Owned**
- **Archive / Restore**
- **Tag add / remove**
- **Move to location / clear location**
- **Lend to contact**
- **Delete**

Use **Select visible** to select all currently filtered items, and **Clear**
to reset the selection.

---

## Adding items

Tap the **+** (FAB) to open the **Add item** dialog.

| Method | How |
|---|---|
| **Barcode / QR code** | Tap the scanner icon in the toolbar before opening the dialog; the barcode lookup fills in the title automatically. |
| **Barcode from saved image** | Tap the image icon in the toolbar and choose a photo / screenshot containing a barcode. |
| **ISBN / EAN** | Type or paste the number in the **Title** field; tap **Look up** to pre-fill metadata. |
| **URL** | Paste a product page URL; tap **Look up** to scrape the title and category. |
| **Manual** | Type the title directly and tap **Add**. |

---

## Item detail

Tap any item row or card to open its detail screen.

- The **photo strip** at the top shows all attached photos. Manuals and the button to
  write an NFC tag are at the bottom.
  - Tap a photo to view it full-screen.
  - Tap the **trash** icon on a thumbnail to delete that photo.
  - Tap the **camera+** card to pick a photo from your gallery and upload it.
- Tap the **pencil icon** to edit all item fields (title, subtitle, notes,
  condition, quantity, price, currency, location).
- Tap **Save** at the bottom to send your edits to the server.

---

## Barcode scanning

Tap the **QR/barcode icon** in the collection detail toolbar to open the
camera scanner. Point at any barcode or QR code. The app sends the code to
the server, which searches several providers for a match and returns a list
of candidates. Choose one to pre-fill the add-item dialog.

If you already have a product photo or screenshot, tap the **image icon** in
the same toolbar. Tangible scans the saved image for a barcode and runs the same
candidate lookup flow.

---

## Chores and tasks

- The **Tasks** tab has your own chores, the one-off tasks of all your
  collections, and the scoreboard.
- A collection's chores are behind the **chores icon** at the top of the
  collection.
- A chore can be completed once it is due. Until then its button is grey.

---

## Alerts

The **Alerts** tab shows all upcoming and overdue alerts across every collection:

- **Time window chips** (7d / 14d / 30d / 60d / 90d) — narrow or widen the look-ahead window.
- **Kind filter chips** — tap any alert kind (Maintenance, Chore, Low stock, etc.) to show only that category.
- **Overdue** alerts are highlighted in red with the number of days past due.
- Tap **Refresh** to re-fetch alerts from the server.

### Daily alert notifications

The app checks for alerts within your configured lead time once per day in the background (when the device has network). If any alerts are found for kinds where **App** notifications are enabled, a single grouped notification appears in the system tray. Tapping it opens the Maintenance screen.

- **Android 13+:** The app asks for notification permission on first launch. Without it, daily notifications are silently suppressed but the Maintenance screen still works.
- **No setup required by the server admin** — this uses Android's built-in alarm system, not Firebase.

---

## Settings

Access Settings from the hamburger menu on the Collections screen.

- **Server URL** — the address of your Tangible server.
- **Test connection** — checks that Tangible is working at the server address.
- **Notifications** — per-kind toggle for **App** push notifications. Enable or disable each alert kind (maintenance, chores, expiry, etc.) independently. The toggle here controls whether the daily background job posts a notification for that kind; web browser and email channels are managed in the web settings.
- **Sign out** — clears your session.

---

## Grocery list

Access **Grocery List** from the hamburger menu on the Collections screen.

The grocery list is a shared shopping list across all your collections. It
combines two sources:

- **Depleted items** — any pantry or inventory item marked as depleted (or
  whose quantity has fallen below its minimum) appears automatically.
- **Ad-hoc items** — tap the **+** (FAB) in the bottom-right corner to add
  a one-off item (name, optional quantity and unit) that is not tied to an
  existing inventory item.

### Shopping

- Tap **Mark purchased** on a row to check it off. For depleted inventory
  items this also restocks the item on the server (clears the depleted flag).
- Ad-hoc entries are removed from the list when marked purchased.

### Store and aisle sorting

Tap the **store icon** in the top bar to open store management.

1. Create a store (e.g. "Whole Foods").
2. Add aisles in the order you walk them (Produce, Dairy, Frozen, ...).
3. Assign one or more category slugs to each aisle so Tangible knows which
   items belong there.
4. Select the store from the grocery list screen. Items are re-sorted into
   aisle order so you can shop top-to-bottom without backtracking.

Store and aisle configuration is shared with the web client and stored on
the server; changes made on one device are immediately visible on the other.

---

## About

The About screen (hamburger menu → About) shows:

- The installed app version.
- A link to the source repository at [github.com/bradbrownjr/tangible](https://github.com/bradbrownjr/tangible).
- A **What's new** button that loads the full changelog from your server.

---

## Offline behaviour

The app keeps a copy of your data on the phone and shows it when your server
can't be reached: when you have no signal, when you are away from a server that
only works at home, or when the server is down. A banner at the top of the screen
tells you that you are looking at the saved copy.

| Works from the saved copy | Needs a connection |
|---|---|
| Collections and their items | Archived items you have not opened |
| Item details, locations and manuals | Other photos you have not opened yet |
| Photos you have opened before, and a small version of each item's main photo | Barcode lookup |
| Shopping lists, stores and aisles | |
| Chores, tasks, the scoreboard and alerts | |
| Search on the Home tab, except for tags and the text of attached files | |

The copy is updated when you open or pull down a screen, right after you sign in,
and every 15 minutes in the background while the phone is online. It is deleted
when you sign out.

The small photos are downloaded in the background, only while the phone is charging
and on a connection without a data limit, such as Wi-Fi. That is about one photo a
second, so a large collection takes a while the first time. They use at most 100 MB,
and the newest photos come first.

These changes are saved on the phone when the server can't be reached:

- adding a shopping list entry, marking it purchased or deleting it
- restocking a depleted item from the shopping list
- completing a chore or a task
- adding a chore

What you add to a list, complete or mark purchased is shown that way at once, and you
can check off or delete an entry the server doesn't have yet. Changing an entry's
name, quantity or notes needs a connection. A chore counts from
the time you completed it, not from when the server heard of it. A chore you add is
not on the list until the server has it. The app sends
the change when the connection returns and keeps trying if the server is down. If you are signed out first, they wait until the same account signs in
again.

If Tangible refuses a saved change, for example because the entry was deleted,
the app shows a message with the change and the reason. For a chore it also shows
the notes and dates you entered, and for a new list entry its brand, quantity and
notes. You can copy the text. The message stays
until you tap **Close**. You also get it if somebody else completed the chore
before your phone was back online.

Everything else, such as adding or editing items in a collection, needs a live connection. If the
server can't be reached, the app says that nothing was saved and keeps what you
typed on the screen, so you can try again.

---

## Permissions

| Permission | Required for |
|---|---|
| Internet | All server communication |
| Camera | Barcode scanning |
| Read media images | Picking photos from the gallery to attach to items |

If you deny camera or media access you can still use the app; scanning and
photo upload will not be available until you grant the permission in
**Android Settings → Apps → Tangible → Permissions**.
