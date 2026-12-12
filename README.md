# EMI Meter

Android app for checking the interference around industrial servo motors and drives with a phone.
Readings are relative (good for comparing places, shielding and cable routing), not a certified measurement.

## Magnetic page
Phone magnetometer, low-frequency magnetic field in µT.
- **AC field**: RMS variation of the field vector over the last second.
- **Change since Zero**: press *Zero* away from the motor, then approach it.
- History graph of the last 15 s; max hold; warning when the sensor saturates.

The magnetometer samples only ~50–500 times per second, so it does not see kHz switching noise.

## Spectrum page
FFT spectrum 20 Hz – 24 kHz (4096 points, Hann, dBFS) of the audio input:
- built-in mic: the acoustic whine of the drive's PWM (typically 4–16 kHz) shows as a sharp peak;
- a pickup coil (1–10 mH inductor, ~1–2 kΩ in series if the phone does not detect it) on the headset jack
  or a USB-C audio adapter: the magnetic field itself.

Shows total level, <1 kHz / >1 kHz band levels, the 4 strongest peaks, max hold, freeze, touch cursor.
Uses the UNPROCESSED audio source when the phone supports it (no AGC / noise suppression).

RF EMI above 24 kHz (conducted 150 kHz–30 MHz, radiated up to 1 GHz) cannot be measured with a phone.

## Build
`sh /c/EMIMeter/build.sh install` (no Gradle; JDK 17 + Android SDK build-tools 34 in C:\AndroidBuild).
