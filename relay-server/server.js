/**
 * Screen Monitoring Relay Server
 * 
 * This server acts as a relay between the Android host (screen sender)
 * and web clients (viewers). It does NOT store or analyze any screen data.
 * 
 * Security Features:
 * - Token-based session authentication
 * - Automatic session expiration
 * - One host per session
 * - TLS encryption (when deployed with HTTPS)
 */

const WebSocket = require('ws');
const { v4: uuidv4 } = require('uuid');
const express = require('express');
const http = require('http');
const path = require('path');

const app = express();
const server = http.createServer(app);
const wss = new WebSocket.Server({ server });

// Session storage (in-memory, no persistence)
const sessions = new Map();

// Session configuration
const SESSION_TIMEOUT = 30 * 60 * 1000; // 30 minutes
const HEARTBEAT_INTERVAL = 30000; // 30 seconds

// Serve static files from web-client
app.use(express.static(path.join(__dirname, '../web-client')));

// API endpoint to create a new session
app.get('/api/create-session', (req, res) => {
    const sessionId = uuidv4().substring(0, 8).toUpperCase();
    const hostToken = uuidv4();
    const viewerToken = uuidv4();

    sessions.set(sessionId, {
        hostToken,
        viewerToken,
        host: null,
        viewers: new Set(),
        createdAt: Date.now(),
        lastActivity: Date.now()
    });

    // Auto-expire session
    setTimeout(() => {
        if (sessions.has(sessionId)) {
            const session = sessions.get(sessionId);
            if (session.host) session.host.close();
            session.viewers.forEach(v => v.close());
            sessions.delete(sessionId);
            console.log(`Session ${sessionId} expired`);
        }
    }, SESSION_TIMEOUT);

    res.json({
        sessionId,
        hostToken,
        viewerToken,
        expiresIn: SESSION_TIMEOUT / 1000
    });

    console.log(`New session created: ${sessionId}`);
});

// API endpoint to get session info (for viewers)
app.get('/api/session/:sessionId', (req, res) => {
    const { sessionId } = req.params;
    const session = sessions.get(sessionId.toUpperCase());

    if (!session) {
        return res.status(404).json({ error: 'Session not found' });
    }

    res.json({
        sessionId: sessionId.toUpperCase(),
        hasHost: !!session.host,
        viewerCount: session.viewers.size,
        createdAt: session.createdAt
    });
});

// Health check endpoint
app.get('/api/health', (req, res) => {
    res.json({
        status: 'ok',
        activeSessions: sessions.size,
        uptime: process.uptime()
    });
});

// WebSocket connection handler
wss.on('connection', (ws, req) => {
    console.log('New WebSocket connection');

    ws.isAlive = true;
    ws.sessionId = null;
    ws.role = null;

    ws.on('pong', () => {
        ws.isAlive = true;
    });

    ws.on('message', (data) => {
        try {
            const message = JSON.parse(data);
            handleMessage(ws, message);
        } catch (e) {
            console.error('Invalid message:', e.message);
            ws.send(JSON.stringify({ type: 'error', message: 'Invalid JSON' }));
        }
    });

    ws.on('close', () => {
        handleDisconnect(ws);
    });

    ws.on('error', (error) => {
        console.error('WebSocket error:', error.message);
    });
});

function handleMessage(ws, message) {
    const { type } = message;

    switch (type) {
        case 'host-join':
            handleHostJoin(ws, message);
            break;

        case 'viewer-join':
            handleViewerJoin(ws, message);
            break;

        case 'screen-frame':
            handleScreenFrame(ws, message);
            break;

        case 'host-stop':
            handleHostStop(ws);
            break;

        default:
            ws.send(JSON.stringify({ type: 'error', message: 'Unknown message type' }));
    }
}

function handleHostJoin(ws, message) {
    const { sessionId, token } = message;
    const session = sessions.get(sessionId?.toUpperCase());

    if (!session) {
        ws.send(JSON.stringify({ type: 'error', message: 'Session not found' }));
        return;
    }

    if (session.hostToken !== token) {
        ws.send(JSON.stringify({ type: 'error', message: 'Invalid host token' }));
        return;
    }

    if (session.host) {
        ws.send(JSON.stringify({ type: 'error', message: 'Host already connected' }));
        return;
    }

    session.host = ws;
    ws.sessionId = sessionId.toUpperCase();
    ws.role = 'host';
    session.lastActivity = Date.now();

    ws.send(JSON.stringify({
        type: 'host-joined',
        sessionId: ws.sessionId,
        viewerCount: session.viewers.size
    }));

    // Notify viewers
    session.viewers.forEach(viewer => {
        viewer.send(JSON.stringify({ type: 'host-connected' }));
    });

    console.log(`Host joined session: ${ws.sessionId}`);
}

function handleViewerJoin(ws, message) {
    const { sessionId } = message;
    const session = sessions.get(sessionId?.toUpperCase());

    if (!session) {
        ws.send(JSON.stringify({ type: 'error', message: 'Session not found' }));
        return;
    }

    session.viewers.add(ws);
    ws.sessionId = sessionId.toUpperCase();
    ws.role = 'viewer';
    session.lastActivity = Date.now();

    ws.send(JSON.stringify({
        type: 'viewer-joined',
        sessionId: ws.sessionId,
        hasHost: !!session.host
    }));

    // Notify host of new viewer
    if (session.host) {
        session.host.send(JSON.stringify({
            type: 'viewer-count',
            count: session.viewers.size
        }));
    }

    console.log(`Viewer joined session: ${ws.sessionId}, total viewers: ${session.viewers.size}`);
}

function handleScreenFrame(ws, message) {
    if (ws.role !== 'host') {
        ws.send(JSON.stringify({ type: 'error', message: 'Only host can send frames' }));
        return;
    }

    const session = sessions.get(ws.sessionId);
    if (!session) return;

    session.lastActivity = Date.now();

    // Relay frame to all viewers (no storage, no inspection)
    const frameMessage = JSON.stringify({
        type: 'screen-frame',
        data: message.data,
        timestamp: Date.now()
    });

    session.viewers.forEach(viewer => {
        if (viewer.readyState === WebSocket.OPEN) {
            viewer.send(frameMessage);
        }
    });
}

function handleHostStop(ws) {
    if (ws.role !== 'host') return;

    const session = sessions.get(ws.sessionId);
    if (!session) return;

    // Notify all viewers
    session.viewers.forEach(viewer => {
        viewer.send(JSON.stringify({ type: 'host-stopped' }));
    });

    console.log(`Host stopped sharing: ${ws.sessionId}`);
}

function handleDisconnect(ws) {
    if (!ws.sessionId) return;

    const session = sessions.get(ws.sessionId);
    if (!session) return;

    if (ws.role === 'host') {
        session.host = null;
        // Notify viewers
        session.viewers.forEach(viewer => {
            viewer.send(JSON.stringify({ type: 'host-disconnected' }));
        });
        console.log(`Host disconnected from session: ${ws.sessionId}`);
    } else if (ws.role === 'viewer') {
        session.viewers.delete(ws);
        // Notify host
        if (session.host) {
            session.host.send(JSON.stringify({
                type: 'viewer-count',
                count: session.viewers.size
            }));
        }
        console.log(`Viewer disconnected from session: ${ws.sessionId}`);
    }
}

// Heartbeat to detect stale connections
const heartbeat = setInterval(() => {
    wss.clients.forEach(ws => {
        if (!ws.isAlive) {
            console.log('Terminating stale connection');
            return ws.terminate();
        }
        ws.isAlive = false;
        ws.ping();
    });
}, HEARTBEAT_INTERVAL);

wss.on('close', () => {
    clearInterval(heartbeat);
});

// Start server
const PORT = process.env.PORT || 3000;
server.listen(PORT, () => {
    console.log(`
╔═══════════════════════════════════════════════════════════╗
║       Screen Monitoring Relay Server                      ║
║                                                           ║
║   Status: Running                                         ║
║   Port: ${PORT}                                              ║
║   Web Client: http://localhost:${PORT}                       ║
║                                                           ║
║   This server is a relay only.                            ║
║   No screen data is stored or analyzed.                   ║
╚═══════════════════════════════════════════════════════════╝
    `);
});
