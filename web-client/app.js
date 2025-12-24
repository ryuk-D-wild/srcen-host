/**
 * Screen Share Web Client
 * 
 * Viewer application for remote screen monitoring.
 * Connects to relay server via WebSocket to receive screen frames.
 */

class ScreenViewer {
    constructor() {
        this.ws = null;
        this.sessionId = null;
        this.sessionData = null;
        this.canvas = document.getElementById('screenCanvas');
        this.ctx = this.canvas.getContext('2d');
        this.isConnected = false;
        this.frameCount = 0;
        this.lastFpsUpdate = Date.now();
        this.fps = 0;

        this.initElements();
        this.bindEvents();
    }

    initElements() {
        // Connection elements
        this.connectPanel = document.getElementById('connectPanel');
        this.viewerPanel = document.getElementById('viewerPanel');
        this.sessionInput = document.getElementById('sessionInput');
        this.connectBtn = document.getElementById('connectBtn');
        this.createSessionBtn = document.getElementById('createSessionBtn');
        this.disconnectBtn = document.getElementById('disconnectBtn');

        // Status elements
        this.connectionStatus = document.getElementById('connectionStatus');
        this.currentSessionEl = document.getElementById('currentSession');
        this.viewerStatus = document.getElementById('viewerStatus');
        this.waitingOverlay = document.getElementById('waitingOverlay');
        this.fpsCounter = document.getElementById('fpsCounter');
        this.resolutionEl = document.getElementById('resolution');

        // Modal elements
        this.sessionModal = document.getElementById('sessionModal');
        this.closeModal = document.getElementById('closeModal');
        this.modalSessionId = document.getElementById('modalSessionId');
        this.modalHostToken = document.getElementById('modalHostToken');
        this.copySessionBtn = document.getElementById('copySessionBtn');

        // Other controls
        this.fullscreenBtn = document.getElementById('fullscreenBtn');
        this.screenContainer = document.getElementById('screenContainer');
        this.toastContainer = document.getElementById('toastContainer');
    }

    bindEvents() {
        // Connect button
        this.connectBtn.addEventListener('click', () => this.connect());

        // Enter key on input
        this.sessionInput.addEventListener('keypress', (e) => {
            if (e.key === 'Enter') this.connect();
        });

        // Auto-uppercase input
        this.sessionInput.addEventListener('input', (e) => {
            e.target.value = e.target.value.toUpperCase();
        });

        // Create session button
        this.createSessionBtn.addEventListener('click', () => this.createSession());

        // Disconnect button
        this.disconnectBtn.addEventListener('click', () => this.disconnect());

        // Modal controls
        this.closeModal.addEventListener('click', () => this.hideModal());
        this.copySessionBtn.addEventListener('click', () => this.copySessionToClipboard());

        // Fullscreen toggle
        this.fullscreenBtn.addEventListener('click', () => this.toggleFullscreen());

        // ESC to exit fullscreen
        document.addEventListener('keydown', (e) => {
            if (e.key === 'Escape' && this.screenContainer.classList.contains('fullscreen')) {
                this.screenContainer.classList.remove('fullscreen');
            }
        });

        // Click outside modal to close
        this.sessionModal.addEventListener('click', (e) => {
            if (e.target === this.sessionModal) this.hideModal();
        });
    }

    getServerUrl() {
        const protocol = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
        return `${protocol}//${window.location.host}`;
    }

    async createSession() {
        try {
            const response = await fetch('/api/create-session');
            if (!response.ok) throw new Error('Failed to create session');

            this.sessionData = await response.json();

            this.modalSessionId.textContent = this.sessionData.sessionId;
            this.modalHostToken.textContent = this.sessionData.hostToken;
            this.sessionModal.classList.add('active');

            this.showToast('Session created successfully!', 'success');
        } catch (error) {
            console.error('Create session error:', error);
            this.showToast('Failed to create session', 'error');
        }
    }

    hideModal() {
        this.sessionModal.classList.remove('active');
    }

    async copySessionToClipboard() {
        if (!this.sessionData) return;

        const text = `Session ID: ${this.sessionData.sessionId}\nHost Token: ${this.sessionData.hostToken}`;

        try {
            await navigator.clipboard.writeText(text);
            this.showToast('Copied to clipboard!', 'success');
        } catch (error) {
            // Fallback for older browsers
            const textarea = document.createElement('textarea');
            textarea.value = text;
            document.body.appendChild(textarea);
            textarea.select();
            document.execCommand('copy');
            document.body.removeChild(textarea);
            this.showToast('Copied to clipboard!', 'success');
        }
    }

    connect() {
        const sessionId = this.sessionInput.value.trim().toUpperCase();

        if (!sessionId || sessionId.length !== 8) {
            this.showToast('Please enter a valid 8-character session ID', 'warning');
            this.sessionInput.focus();
            return;
        }

        this.sessionId = sessionId;
        this.updateStatus('connecting');

        try {
            this.ws = new WebSocket(this.getServerUrl());

            this.ws.onopen = () => this.handleOpen();
            this.ws.onmessage = (event) => this.handleMessage(event);
            this.ws.onclose = () => this.handleClose();
            this.ws.onerror = (error) => this.handleError(error);
        } catch (error) {
            console.error('WebSocket connection error:', error);
            this.showToast('Failed to connect to server', 'error');
            this.updateStatus('offline');
        }
    }

    handleOpen() {
        console.log('WebSocket connected');

        // Join as viewer
        this.ws.send(JSON.stringify({
            type: 'viewer-join',
            sessionId: this.sessionId
        }));
    }

    handleMessage(event) {
        try {
            const message = JSON.parse(event.data);

            switch (message.type) {
                case 'viewer-joined':
                    this.onViewerJoined(message);
                    break;

                case 'host-connected':
                    this.onHostConnected();
                    break;

                case 'host-disconnected':
                case 'host-stopped':
                    this.onHostDisconnected();
                    break;

                case 'screen-frame':
                    this.onScreenFrame(message);
                    break;

                case 'error':
                    this.showToast(message.message, 'error');
                    if (!this.isConnected) {
                        this.disconnect();
                    }
                    break;
            }
        } catch (error) {
            console.error('Message parse error:', error);
        }
    }

    onViewerJoined(message) {
        this.isConnected = true;
        this.updateStatus('online');

        // Show viewer panel
        this.connectPanel.style.display = 'none';
        this.viewerPanel.style.display = 'flex';
        this.currentSessionEl.textContent = `Session: ${message.sessionId}`;

        if (message.hasHost) {
            this.onHostConnected();
        } else {
            this.viewerStatus.textContent = 'Waiting for host...';
            this.waitingOverlay.classList.remove('hidden');
        }

        this.showToast('Connected to session', 'success');
    }

    onHostConnected() {
        this.viewerStatus.textContent = 'Host connected - Receiving screen';
        this.waitingOverlay.classList.add('hidden');
        this.showToast('Host started sharing', 'success');
    }

    onHostDisconnected() {
        this.viewerStatus.textContent = 'Host disconnected';
        this.waitingOverlay.classList.remove('hidden');
        this.showToast('Host stopped sharing', 'warning');
    }

    onScreenFrame(message) {
        // Decode and display the frame
        const img = new Image();

        img.onload = () => {
            // Resize canvas to match image
            if (this.canvas.width !== img.width || this.canvas.height !== img.height) {
                this.canvas.width = img.width;
                this.canvas.height = img.height;
                this.resolutionEl.textContent = `${img.width}×${img.height}`;
            }

            // Draw frame
            this.ctx.drawImage(img, 0, 0);

            // Update FPS counter
            this.frameCount++;
            const now = Date.now();
            if (now - this.lastFpsUpdate >= 1000) {
                this.fps = this.frameCount;
                this.frameCount = 0;
                this.lastFpsUpdate = now;
                this.fpsCounter.textContent = `${this.fps} FPS`;
            }
        };

        img.onerror = () => {
            console.error('Failed to decode frame');
        };

        // Set image source (expecting base64 JPEG data)
        img.src = message.data;
    }

    handleClose() {
        console.log('WebSocket closed');
        if (this.isConnected) {
            this.showToast('Disconnected from server', 'warning');
        }
        this.cleanup();
    }

    handleError(error) {
        console.error('WebSocket error:', error);
        this.showToast('Connection error', 'error');
    }

    disconnect() {
        if (this.ws) {
            this.ws.close();
        }
        this.cleanup();
    }

    cleanup() {
        this.isConnected = false;
        this.ws = null;
        this.sessionId = null;
        this.frameCount = 0;
        this.fps = 0;

        // Reset UI
        this.updateStatus('offline');
        this.connectPanel.style.display = 'block';
        this.viewerPanel.style.display = 'none';
        this.sessionInput.value = '';
        this.fpsCounter.textContent = '0 FPS';
        this.resolutionEl.textContent = '-';

        // Clear canvas
        this.ctx.clearRect(0, 0, this.canvas.width, this.canvas.height);

        // Exit fullscreen if active
        if (this.screenContainer.classList.contains('fullscreen')) {
            this.screenContainer.classList.remove('fullscreen');
        }
    }

    updateStatus(status) {
        const dot = this.connectionStatus.querySelector('.status-dot');
        const text = this.connectionStatus.querySelector('.status-text');

        dot.className = 'status-dot ' + status;

        switch (status) {
            case 'offline':
                text.textContent = 'Disconnected';
                break;
            case 'connecting':
                text.textContent = 'Connecting...';
                break;
            case 'online':
                text.textContent = 'Connected';
                break;
        }
    }

    toggleFullscreen() {
        this.screenContainer.classList.toggle('fullscreen');
    }

    showToast(message, type = 'info') {
        const toast = document.createElement('div');
        toast.className = `toast ${type}`;

        const icon = this.getToastIcon(type);

        toast.innerHTML = `
            ${icon}
            <span class="toast-message">${message}</span>
        `;

        this.toastContainer.appendChild(toast);

        // Remove after 4 seconds
        setTimeout(() => {
            toast.style.opacity = '0';
            toast.style.transform = 'translateX(100%)';
            setTimeout(() => toast.remove(), 300);
        }, 4000);
    }

    getToastIcon(type) {
        switch (type) {
            case 'success':
                return `<svg class="toast-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                    <polyline points="20 6 9 17 4 12"/>
                </svg>`;
            case 'error':
                return `<svg class="toast-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                    <circle cx="12" cy="12" r="10"/>
                    <line x1="15" y1="9" x2="9" y2="15"/>
                    <line x1="9" y1="9" x2="15" y2="15"/>
                </svg>`;
            case 'warning':
                return `<svg class="toast-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                    <path d="M10.29 3.86L1.82 18a2 2 0 0 0 1.71 3h16.94a2 2 0 0 0 1.71-3L13.71 3.86a2 2 0 0 0-3.42 0z"/>
                    <line x1="12" y1="9" x2="12" y2="13"/>
                    <line x1="12" y1="17" x2="12.01" y2="17"/>
                </svg>`;
            default:
                return `<svg class="toast-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                    <circle cx="12" cy="12" r="10"/>
                    <line x1="12" y1="16" x2="12" y2="12"/>
                    <line x1="12" y1="8" x2="12.01" y2="8"/>
                </svg>`;
        }
    }
}

// Initialize app when DOM is ready
document.addEventListener('DOMContentLoaded', () => {
    window.screenViewer = new ScreenViewer();
});
