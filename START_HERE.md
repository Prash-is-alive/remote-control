# 🎛️ Smart Remote Setup Guide

Your Smart Remote Control System for LG WebOS TV & Haier AC is ready!

## 📋 What You Have

- **backend.py** — Python Flask server that controls your TV & AC
- **smart-remote-updated.html** — Web app for controlling everything
- **requirements.txt** — Python dependencies

---

## 🚀 Quick Start (3 Steps)

### Step 1: Install Dependencies
```bash
pip install -r requirements.txt
```

### Step 2: Start the Backend Server
```bash
python3 backend.py
```

You should see:
```
Starting Smart Remote Backend...
TV IP: 192.168.1.106:9222
Running on http://0.0.0.0:5000
```

### Step 3: Open the Web App
**On your mobile phone**, open the file:
```
smart-remote-updated.html
```

Or if running a local web server:
```
http://YOUR_COMPUTER_IP:8000/smart-remote-updated.html
```

---

## 📱 How to Use

### TV Control
- **Power** — Toggle TV on/off
- **Navigation** — Use D-Pad (arrow keys)
- **Volume** — Slide or use +/- buttons
- **Channels** — Up/Down buttons
- **Text Input** — Type text and press Enter (for search)
- **Voice Search** — Tap 🎤 and speak (searches on TV)
- **Apps** — Quick launch Netflix, YouTube, etc.

### AC Control
1. **Log in** — Enter your HaiSmart email/password
2. **Control** — Adjust temperature, mode, fan speed
3. **Features** — Enable sleep mode, eco mode

---

## 🔧 Technical Details

### Backend Architecture
- **TV Control** — Uses WebSocket connection to LG WebOS TV
- **AC Control** — Uses HaiSmart cloud API (requires login)
- **API** — REST endpoints on port 5000

### API Endpoints

**TV:**
- `GET /api/tv/connect` — Connect to TV
- `POST /api/tv/power` — Toggle power
- `POST /api/tv/volume` — Set volume (0-100)
- `POST /api/tv/navigate` — Navigate (up/down/left/right)
- `POST /api/tv/text` — Send text input
- `POST /api/tv/app/launch` — Launch app

**AC:**
- `POST /api/ac/login` — Login to HaiSmart
- `POST /api/ac/power/on` — Turn AC on
- `POST /api/ac/power/off` — Turn AC off
- `POST /api/ac/temperature` — Set temperature
- `POST /api/ac/mode` — Set mode (cool/heat/auto/dry/fan)
- `POST /api/ac/fan-speed` — Set fan speed
- `POST /api/ac/sleep-mode` — Enable/disable sleep
- `POST /api/ac/eco-mode` — Enable/disable eco

---

## ⚠️ Important Notes

1. **TV Connection**
   - Make sure TV is on same WiFi network as your computer
   - TV must have Developer Mode enabled (you already did this!)
   - First connection might take a few seconds

2. **AC Control**
   - HaiSmart credentials are stored locally in your browser
   - Not sent to any external server (only to Haier's servers)
   - You must be logged into HaiSmart account for AC control

3. **Backend Server**
   - Must be running on your computer
   - Web app connects to `localhost:5000`
   - Keep it running while using the app

---

## 🆘 Troubleshooting

### "Backend not running - Start the server first"
- Solution: Run `python3 backend.py` in terminal

### "Failed to connect to TV"
- Check TV is on same WiFi network
- Check TV IP address is correct (should be 192.168.1.106)
- Try restarting TV

### "Login failed" for AC
- Double-check HaiSmart email/password
- Make sure you have internet connection
- Haier API might be temporarily unavailable

### Voice input not working
- Only works on mobile browsers (iOS Safari, Chrome)
- Must grant microphone permission
- Try different language if English doesn't work

---

## 📝 File Locations

```
/Users/prashantsingh/
├── backend.py                (Backend server)
├── smart-remote-updated.html (Web app - use this one!)
├── smart-remote.html         (Old version - don't use)
├── requirements.txt          (Dependencies)
└── START_HERE.md            (This file)
```

---

## 🎉 That's It!

You now have a custom smart remote that:
- ✅ Controls your TV privately (local WiFi)
- ✅ Controls your AC (through HaiSmart)
- ✅ Voice input for hands-free control
- ✅ No bloatware or unnecessary features
- ✅ All from one simple interface

**Enjoy!** 🎛️📺❄️
