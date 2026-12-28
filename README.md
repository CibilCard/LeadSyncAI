# LeadSync AI v2.0 (Xiaomi Call CRM + FD Priority Filters + WhatsApp + Follow-Up Pop-Ups)

आपके `Leads_Report_*.csv` / `.xlsx` के सभी कॉलम और FD स्टेटस के अनुसार बना हुआ पूरा Android ऐप।

## v2.0 में नए फीचर्स
1. **FD Calling Priority Filters:**
   - **FD बाकी (FD Pending):** FD Payment Failed / Refunded / Application In-Progress / KYC Pending लीड्स
   - **Link Shared:** नई लीड्स जहाँ अभी आवेदन शुरू नहीं हुआ
   - **FD बनी (FD Done):** Sale Completed / FD Payment Successful / Card Approved लीड्स
   - **Rejected & Expired:** रिजेक्टेड, एक्सपायर्ड और 5 दिन के अंदर एक्सपायर होने वाली लीड्स (`Expiring ≤5d`)
2. **1-Tap Call + WhatsApp + Previous Summary:** हर लीड कार्ड और डिटेल शीट में सीधे **Call**, **WhatsApp** (प्री-फिल्ड हिंदी मैसेज के साथ) और पिछली बातचीत की **AI Summary** एक साथ दिखती है।
3. **Dedicated Follow-Up & Positive Tab + Pop-Up Notification:** अलग टैब में सभी Positive और Follow-Up लीड्स एक क्लिक पर दिखेंगी, और रिमाइंडर सेट करने या Gemini द्वारा Positive/Follow-Up डिटेक्ट होने पर फोन पर **Notification Pop-Up** आएगा।

## APK कैसे बनाएं?
- **बिना Android Studio (GitHub Actions):** इस ZIP की सभी फाइलें (`.github` फोल्डर सहित) एक प्राइवेट GitHub रिपॉजिटरी में अपलोड करें -> **Actions** टैब से `LeadSyncAI-v2-debug-apk` डाउनलोड करें।
- **Android Studio:** प्रोजेक्ट खोलें -> **Build > Build APK(s)**।
