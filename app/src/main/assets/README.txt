Coco wake-word model setup

1. Create/sign in to a Picovoice Console account: https://console.picovoice.ai/
2. Copy your Picovoice AccessKey into Voice Agent > Coco wake word settings.
3. In Picovoice Console, create a custom wake word for "Coco" and export the Android model.
4. Copy the exported Android .ppn file into this folder and name it:
   coco_android.ppn
5. Rebuild and reinstall the app, then restart the floating service.

The app expects:
app/src/main/assets/coco_android.ppn

The .ppn model is platform-specific. Do not rename an iOS, Windows, or Linux model to an Android filename.
The AccessKey is saved in local app preferences, not in this repository. Do not commit your key.
The AccessKey is still present in the installed app's private storage and should be treated as a credential.

Wake detection is performed on-device by Porcupine. Speech-to-text still uses Android's configured recognition service.
