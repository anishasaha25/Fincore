# FinCore design system

Two surfaces share one token set:
- **The front door** (`/login`, `/register`) is a landing page in Persuade mode: a full-bleed
  photograph, a glass navigation bar, and sign-in in a dialog.
- **The app** is in Operate mode: calm, quiet, and fast to scan.

The principles follow modern business banking products, with Mercury's site and public demo as
the reference. FinCore uses its own accent, typeface, imagery, mark and per-account seals, so it
shares Mercury's discipline without wearing its brand.

## Principles

1. **Dark by default, light on request.** `index.html` sets `data-theme` before first paint,
   from `localStorage['fc.theme']`, falling back to dark. The toggle in the top bar switches
   themes with a circular reveal from the button (View Transitions API), or instantly when
   motion is reduced.
2. **One neutral family.** Every grey is the same slate-violet tint (`--tint`) at a different
   strength: 8–9% for fills, 12–14% for dividers, 20–24% for control edges. Dark mode retunes the
   tint, not the structure.
3. **One colour that means "do this".** Cobalt is used for the primary action, focus, and the
   data series the page is about. Secondary actions are soft grey pills.
4. **Light type, and figures first.** Hanken Grotesk at weight 400–520. Money is the largest
   thing on a card, and cents are set small and raised.
5. **Motion has a job.** Pages fade in and their sections rise in sequence, the sidebar
   collapses smoothly, dialogs lift in and fade out, and the hero photo drifts slowly.
   `prefers-reduced-motion` turns all of it off.
6. **Status is text plus colour.** Failed amounts are struck through, never shown as money that
   moved.

## Tokens (`frontend/src/styles.css`)

| Token | Light | Dark | Job |
|---|---|---|---|
| `--bg` | `#F5F6F9` | `#0D0E13` | Page ground |
| `--side` | `#FBFBFD` | `#0A0B0F` | Sidebar |
| `--surface` | `#FFFFFF` | `#14151C` | Cards, tables, inputs |
| `--raised` | `#FFFFFF` | `#1C1D26` | Dialogs, active segment |
| `--text` … `--text-4` | `#1D1E28` → `#707286` | `#ECEDF3` → `#86889E` | Ink to captions, all ≥4.5:1 |
| `--accent` / `--accent-text` | `#3350D0` / `#3350D0` | `#4C67E6` / `#93A6F8` | Button fill / accent used as text, line or focus |
| `--settled` `--pending` `--flagged` | `#17794A` `#9A5A00` `#C2321F` | `#4CC38A` `#E7A83E` `#F47B68` | State, always with text |
| `--c1`…`--c7`, `--bar` | blue steps | blue steps, inverted | Allocation ring, volume bars |

Pills, notes and tinted buttons derive their fills from the state colour with `color-mix`, so
both themes stay consistent without extra tokens. Shape: cards have a 14px radius, controls
9px, dialogs 18px, and buttons are fully rounded.

## App shell

- **Two-level floating sidebar.** It sits as a rounded card inset 12px from the page edge, made
  of two parts:
  - **Rail (64px):** section icons with tooltips (Banking and Investing for customers;
    Operations, Review and Administration for staff), a theme toggle, and the person's avatar.
  - **Panel (228px):** the current section's title and pages, with the person's name and email
    and an account menu (⋮) at the bottom.
  - **Collapse:** `[` or the panel button hides the panel and leaves the rail. The choice is
    remembered in `localStorage['fc.side']`.
  - **Colours:** the sidebar has its own tokens (`--sb-*`). It is near-black (`#131315`, rail
    `#0F0F11`) in dark mode and white in light mode.
- **Account menu.** Opened from the avatar or ⋮: theme, collapse, sign out. It supports arrow
  keys and Escape, and closes on an outside click.
- **Phones.** The sidebar becomes a top bar: logo, every page as an icon, then the avatar.
- **Route transition.** Each page fades in and its sections rise with a 50ms stagger.

## Dialogs (`Modal`, `Confirm` in `components/ui.tsx`)

A native `<dialog>` with `showModal()` on a blurred backdrop, closed with an exit animation by
Escape, a backdrop click or ×. A decision dialog follows one anatomy:

1. **Title:** the action in plain words ("Send money", "Approve refund", "Suspend customer").
2. **What is being decided:** `DialogAmount` (the figure, cents raised), `DialogRoute` (from →
   to) or `DialogSubject` (the person, with tinted initials).
3. **Receipt rows:** `DialogRows`, divided by hairlines, never inside a box.
4. **Consequence:** one plain sentence on what happens next.
5. **Actions:** Cancel, plus a solid button that names the action and the amount ("Send
   ₹1,250.00", "Buy for ₹1,752.40"). Any small print, such as the transfer's request key, sits
   at the left of the footer.

Focus starts on the action for money dialogs and on Cancel for destructive ones. Options such as
"Reverse the payment" are full-width checkable rows. The sign-in dialog adds `media`: a strip of
the hero photo with the title set on it, then the seeded people, one per role: Anisha Saha and
Biswanath Saha (customers), Manasi Saha (admin) and Sattwik Sarkar (auditor).

## Front door

- **Hero.** A golden-hour misty forest photo (`public/img/hero-hills.jpg`) fades in, then
  drifts slowly. Gradients keep the navigation and headline legible and fade into the page.
- **Actions.** A glass email field with Open account, which carries the email into sign-up, and
  Launch demo, which opens the sign-in dialog on the demo-profiles tab.
- **Product shot.** A real screenshot of the dark home screen (`public/img/app-home.jpg`) in a
  window frame. It tilts flat as it scrolls into view, using CSS scroll-driven animations where
  the browser supports them.
- **Sections.** Four service cards with a glow that follows the pointer, a security band over a
  photo of Munnar tea hills with three glass fact cards, a closing call to action, and a footer
  with photo credits.
- **Sign-up.** A split screen: the tea-hills photo with a short promise on one side, the form on
  the other. `/login#signin` opens the sign-in dialog directly.

Photos come from Unsplash under the Unsplash License: Aryanditho Rakasiwi (hero) and Ravi
Pinisetti (tea hills). They are self-hosted, so the site makes no third-party requests. Retake
`app-home.jpg` whenever the home screen changes.

## Ask FinCore (`components/Assistant.tsx`)

A full window over the app, opened with ⌘K / Ctrl K, the rail's sparkle button or "Ask about
this" links. It sits on a blurred backdrop and has two parts:

- **Graphite sidebar** (`--ask-side`): New chat, shortcuts into the app, Recent chats (kept in
  `sessionStorage` per user until sign-out; hover to delete), and the questions left today.
  On phones it becomes a drawer.
- **Reading column** (`--ask-main`): the chat title in a serif (`--serif`, used only here),
  which can be renamed with the pencil; the question as a soft grey bubble on the right; the
  answer as plain text; then **result cards** in a row that runs off the right edge.
- **Result cards** are a snapshot of the customer's own data taken when the answer arrives,
  chosen by what was asked: spending categories, holdings, accounts or a transfer draft. The
  picture is a neutral studio grey with one figure drawn from the data in the accent: a price
  line for a holding, a share ring for a category or account, the amount for a transfer. No
  per-card colours or decoration. The name is set in the serif, the figure small and bold
  beside it, as in a catalogue. A transfer card opens the review screen; nothing moves until
  it is confirmed.
- **Answer rhythm:** when there are cards, the lead sentence sits above them and the detail
  below. Copy and Try again sit at the right under each answer.
- **Composer:** the text box, quick-start chips (Spending, Portfolio, Send money) that fill in
  the question, a "+" menu with the model's follow-up questions, and a round send button.
- **Not here:** gradient logos, glow, sparkles, icon-card grids or suggestion pills. The empty
  state is a greeting and a plain list of questions.
