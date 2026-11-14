#!/bin/bash

# Smart Remote Server Startup Script

echo "🎛️  Smart Remote Backend Server"
echo "=================================="
echo ""

# Check if Python 3 is installed
if ! command -v python3 &> /dev/null; then
    echo "❌ Python 3 is not installed"
    echo "Please install Python 3 first"
    exit 1
fi

# Check if requirements are installed
echo "📦 Checking dependencies..."
python3 -c "import flask" 2>/dev/null
if [ $? -ne 0 ]; then
    echo "⚠️  Installing dependencies..."
    pip install -r requirements.txt
    if [ $? -ne 0 ]; then
        echo "❌ Failed to install dependencies"
        exit 1
    fi
fi

echo "✅ Dependencies OK"
echo ""

# Start the server
echo "🚀 Starting backend server..."
echo ""
echo "========================================="
echo "Server running on: http://localhost:5000"
echo "========================================="
echo ""
echo "🌐 Open this in your browser:"
echo "   smart-remote-updated.html"
echo ""
echo "Press Ctrl+C to stop the server"
echo ""

python3 backend.py
