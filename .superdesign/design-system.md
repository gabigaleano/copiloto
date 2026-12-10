# Copiloto — design system

## Product
Copiloto is an Android app for riders and drivers in Argentina. You pick Google Maps or Waze, search a destination ("¿A dónde vamos?"), save places (Casa, Trabajo) and start navigation in one tap. While navigating, a floating widget shows the song playing and the weather on top of the navigator. All copy is in Rioplatense Spanish (voseo: "Navegá", "Guardá", "Tocá").

The main screen is a single scrolling settings-and-launch screen, top to bottom:
1. Brand header (the subject of this design work)
2. "¿A dónde vamos?" search field with a gold "go" button
3. "Navegar con": Google Maps / Waze choice (selected = gold outline + gold text on a dark gold tint)
4. "Lugares": saved places + "Agregar lugar"
5. "Widget": "Abrir solo al navegar" switch, "Mostrar el widget ahora" (gold text action)

## Logo
A solid gold navigation arrow (the Material "navigation" glyph: an arrowhead pointing up with a notched base) on a near-black rounded-square tile. Arrow color #D4AF37, tile #141416. The arrow is the whole brand; there is no other mark. Always use the supplied logo asset, never redraw it, never replace it with initials or emoji.

## Color
- Background: #000000 (true black, OLED)
- Surface (cards, fields): #1C1C1E
- Surface 2 (pressed, dividers): #2C2C2E
- Text: #FFFFFF
- Secondary text: rgba(255,255,255,0.55)
- Brand gold: #D4AF37 (logo, primary actions, selected states, switches). Widget uses a slightly lighter gold #E3B341 for the play button.
- Success #30D158, destructive #FF6961 (rare)
Gold is the only accent. No gradients, no glows, no glass, no shadows.

## Type
System sans (Roboto / Google Sans on device; use "Roboto", "Inter" fallback in mockups). Title 32sp semibold today; body 14–16sp regular; section labels 13sp medium, letter-spaced, 55% white. Tabular figures for numbers.

## Shape & spacing
Screen side padding 20dp. Cards and fields radius 14–16dp. Buttons radius 14dp. Flat: no elevation, separation by surface color only.

## Motion
Short, purposeful: 200–260ms ease-out for slides; nothing animates on its own.

## Constraints
Mobile only, portrait, 360–412dp wide. Dark theme only. Must stay legible at a glance (used on a phone mount).
