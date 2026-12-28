#!/bin/sh
#
# Downloads the Material Symbols (Apache 2.0) the app uses, as vector drawables
# named ic_<symbol>.xml. The results are committed, so a build never needs the
# network; run this only to add an icon. Every SF Symbol name in the data file
# is mapped onto one of these in SymbolMap.kt.
#
# Usage:  sh Android/scripts/fetch_icons.sh
set -eu
cd "$(dirname "$0")/../app/src/main/res/drawable"
BASE=https://raw.githubusercontent.com/google/material-design-icons/master/symbols/android

# Outlined, unfilled.
LINE="motion_photos_on notifications notifications_unread notifications_off warning
  airline_seat_recline_extra swap_vertical_circle sports_gymnastics
  self_improvement directions_walk accessibility_new fitness_center visibility
  front_hand air timer schedule alarm calendar_month mail sports_esports
  music_note eco pets home desktop_windows keyboard clean_hands auto_awesome
  bar_chart settings info add edit delete help play_circle pause_circle
  content_paste document_scanner volume_up volume_off check check_circle error
  cancel public smart_display photo_camera account_box bedtime_off
  keyboard_arrow_up keyboard_arrow_down content_copy close remove"
# Filled, for the SF names that end in .fill and for selected tabs.
FILL="notifications_unread warning water_drop medical_services medication favorite
  pulmonology psychology bedtime light_mode menu_book call local_cafe restaurant
  check_circle add_circle settings info bar_chart lock pause_circle verified cancel"

# The tint is the app's to choose. Some files also carry an autoMirrored line
# after the tag has closed, where it is only stray text.
fetch() { # symbol, remote suffix, local suffix
  file="ic_$1$3.xml"
  [ -s "$file" ] && return 0
  curl -fsS "$BASE/$1/materialsymbolsoutlined/$1$2_24px.xml" |
    sed -e 's/ *android:tint="[^"]*"//' -e '/^ *android:autoMirrored="true">$/d' > "$file"
}
for name in $LINE; do fetch "$name" "" ""; done
for name in $FILL; do fetch "$name" "_fill1" "_fill"; done
