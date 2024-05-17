#!/bin/sh

# zenity without gtk warnings
zen_nospam() {
  zenity 2> >(grep -v 'Gtk' >&2) --title="Atlas Serial Config" --width=300 --height=100 "$@"
}

if groups "$USER" | grep -q "dialout"; then
  atlas
else
  zen_nospam --warning --text="User $USER does not have serial device permissions."
  PASS=$(zen_nospam --entry --hide-text --text="Enter your sudo/admin password:")
  echo "$PASS" | sudo -S usermod -a -G dialout "$USER"
  atlas
fi

# execute atlas
atlas() {
  jre/bin/java --enable-preview --add-exports java.base/java.lang=ALL-UNNAMED --add-exports java.desktop/sun.awt=ALL-UNNAMED --add-exports java.desktop/sun.java2d=ALL-UNNAMED -cp "lib/*" com.github.manevolent.atlas.ui.Atlas
}
