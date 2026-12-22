# Zeiterfassung (Android 10+)

Arbeitszeit manuell oder per Geofence, Fahrten per GPS. Alle Daten bleiben auf dem Handy, die App hat keinen Internetzugriff.

## Installieren
Unter «Releases» `Zeiterfassung.apk` auf dem Handy herunterladen und antippen. Jeder Push auf den Branch `zeiterfassung` baut eine neue APK.

Jeder Build hat einen eigenen Schlüssel. Vor einem Update: in der App unter «Orte» eine Sicherung speichern, App deinstallieren, neue Version installieren, Sicherung einlesen.

## Direkt per USB installieren
Ordner in Android Studio öffnen, Synchronisierung abwarten, Handy mit USB-Debugging anschliessen, oben das Handy wählen und auf «Run» (grünes Dreieck) klicken.

## Einrichten
1. Tab «Orte»: alle Berechtigungen auf «Bereit» bringen, Standort auf «Immer zulassen».
2. Zuhause erfassen, «Beim Verlassen Fahrt aufzeichnen» einschalten.
3. Geschäftsstellen erfassen, «Arbeitszeit hier automatisch erfassen» einschalten.

## Verhalten
- Verlassen eines markierten Orts: Fahrt startet. Ankunft an einem gespeicherten Ort: Fahrt endet.
- Stillstand an einem fremden Ort (Standard 15 Min.): Fahrt endet, die Weiterfahrt wird als neue Fahrt erfasst.
- Ankunft am Arbeitsort: Arbeitszeit startet. Verlassen: sie stoppt. Manuell gestartete Zeiten stoppt nur der Benutzer.
- Vor einer Deinstallation unter «Orte» eine Sicherung speichern.
