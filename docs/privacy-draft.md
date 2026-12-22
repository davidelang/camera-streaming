# Privacy policy draft — Chromecast setup

This file holds the replacement sentences for whoever publishes `https://camera-cast.lang.hm/privacy/`. Publishing that page is not part of the app change. Put these sentences live together with the build that has Chromecast setup.

## Internet

INTERNET is for local Chromecast setup, plus Google Play Billing for the optional tip in the Google Play version.

Sideload, F-Droid, and GitHub builds also declare INTERNET, for that local Chromecast setup.

The app uses the network only to talk to a Chromecast on its local setup network or on the phone's current network, and, in the Google Play version, for the optional tip.

There is no telemetry, analytics, or cloud service.

## Chromecast setup

Chromecast setup talks only to the Chromecast on its local setup network, or to a Chromecast already on the phone's current network.

A Wi-Fi password entered for the Chromecast is encrypted to that Chromecast and is not stored.

## Wi-Fi permissions

Camera Cast declares these Wi-Fi permissions for Chromecast setup:

- ACCESS_NETWORK_STATE
- ACCESS_WIFI_STATE
- CHANGE_WIFI_STATE
- CHANGE_NETWORK_STATE
- CHANGE_WIFI_MULTICAST_STATE
- NEARBY_WIFI_DEVICES, and that permission is not used for location

A Wi-Fi scan uses the fine location permission the app already has for optional GPS in the movie, including on Android 13 and later, because the scan APIs still require it. That scan does not turn on location in the video.
