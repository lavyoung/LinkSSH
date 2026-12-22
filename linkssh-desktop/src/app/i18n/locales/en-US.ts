import type zhCN from "./zh-CN";

const enUS = {
    app: {
        name: "LinkSSH",
        subtitle: "AI Shell Terminal",
    },
    localApiSession: {
        title: "Local service authentication is no longer valid",
        description: "Related operations are paused. Close and restart LinkSSH. Check the results of previously submitted operations after restarting.",
    },
    common: {
        close: "Close",
        settings: "Settings",
    },
    language: {
        label: "Language",
        simplifiedChinese: "简体中文",
        english: "English",
    },
    theme: {
        label: "Theme",
        light: {
            name: "Light",
            description: "A high-contrast light theme for bright environments",
        },
        dark: {
            name: "Dark",
            description: "A neutral dark theme for everyday terminal work",
        },
        midnight: {
            name: "Midnight",
            description: "A GitHub-inspired dark theme with a blue tint",
        },
        forest: {
            name: "Forest",
            description: "A low-saturation dark theme with a green tint",
        },
    },
    header: {
        currentConnection: "Current connection: {{name}}",
        noConnection: "No active connection",
        addConnection: "Add SSH connection",
        addConnectionUnavailable:
            "Host management will be implemented in a later chapter",
        toggleSidebar: "Show or hide host sidebar",
        toggleTerminal: "Show or hide terminal",
        toggleAssistant: "Show or hide AI assistant",
    },
    activity: {
        label: "Sidebar features",
        hosts: "Hosts",
        files: "Files",
        sftp: "SFTP",
        settings: "Settings",
    },
    sidebar: {
        hosts: {
            add: "Add host",
            search: "Search hosts",
            groups: "Saved hosts",
            menu: "Host menu",
            online: "Connected",
            offline: "Not connected",
            backendOnline: "Backend service online",
            refresh: "Refresh host list",
            loading: "Loading hosts…",
            empty: "No saved hosts",
            noMatches: "No matching hosts",
            loadFailed: "Loading failed. Check the network or backend service",
            httpFailed: "Loading failed (HTTP {{status}})",
            loaded: "Host list loaded",
        },
        files: {
            description:
                "File browsing will be implemented in the remote execution chapter.",
        },
        sftp: {
            description:
                "SFTP file transfer will be implemented in the remote execution chapter.",
        },
        settings: {
            description:
                "The complete settings panel will be implemented later in this chapter.",
        },
    },
    hostEditor: {
        create: "Add host configuration",
        edit: "Edit host configuration",
        editSelected: "Edit selected host",
        loading: "Loading full configuration…",
        loadFailed: "Unable to load the configuration. Close and try again",
        notFound: "This host no longer exists. Close and refresh the list",
        invalid: "The backend rejected the configuration. Check your input",
        saveFailed:
            "The save result could not be confirmed. Close and refresh the list before deciding whether to retry.",
        httpFailed: "Save failed (HTTP {{status}}). Check the configuration or service",
    },
    hostDelete: {
        action: "Delete host configuration",
        title: "Confirm host configuration deletion",
        description: "Delete the following connection configuration? A new configuration will be needed to reconnect.",
        address: "Connection address",
        retentionNotice: "Only the host configuration will be deleted. Saved credentials are retained and SSH sessions are not closed.",
        sessionBlocked: "This client still tracks a session, has a session action in progress, or has an unknown connection outcome. Resolve the session first.",
        failed: "The deletion outcome needs verification. Close and refresh the list before proceeding. This dialog will not submit again.",
        confirm: "Confirm deletion",
        deleting: "Deleting…",
        closeAndRefresh: "Close and refresh list",
    },
    hostKey: {
        title: "Verify server identity",
        description: "Verify the fingerprint through a trusted channel, such as the server console or its administrator, before saving trust.",
        notice: "This operation saves the server identity. It does not establish an SSH login session.",
        algorithm: "Public key algorithm",
        fingerprint: "SHA-256 fingerprint",
        expiresAt: "Confirmation expires",
        invalidExpiry: "Expiry time unavailable",
        confirm: "Confirm and save trust",
        confirming: "Saving trust…",
        check: "Verify server identity",
        checking: "Retrieving server identity…",
        trusted: "The server identity is saved. Its public key will still be checked when connecting.",
        probeFailed: "Could not retrieve the server identity. Check the host configuration and backend service before trying again.",
        confirmFailed: "The save outcome could not be confirmed. Close this dialog and check the host state again.",
        confirmationInvalid: "This confirmation is no longer valid. Close the dialog and probe again.",
        endpointChanged: "The host configuration changed. Close the dialog, refresh and probe again.",
        conflict: "The server identity conflicts with the saved record. Close the dialog and investigate.",
        busy: "Probe capacity is busy. Try again later.",
    },
    credential: {
        title: "Save host login password",
        password: "SSH login password",
        notice: "Saving securely stores the password on the backend and associates it with this host. It does not establish an SSH connection or replace existing credentials.",
        handling: "Saved passwords are never filled back in. The input is cleared on submission or close. Spaces are preserved.",
        save: "Save password",
        saving: "Saving password…",
        configure: "Configure login password",
        loading: "Loading host configuration…",
        loadFailed: "Could not load the host configuration. Close this dialog and open it again.",
        alreadyConfigured: "This host already has credentials. This operation does not replace them.",
        endpointChanged: "The host configuration changed. Close this dialog, refresh and enter the password again.",
        saveFailed: "The save outcome could not be confirmed. Close this dialog and reload the host state before deciding whether to enter a password again. No automatic retry is performed.",
        invalid: "The request failed validation. Close this dialog and check the host configuration and input.",
    },
    hostForm: {
        displayName: "Display name",
        hostname: "Hostname or IP address",
        port: "SSH port",
        username: "Login username",
        securityNotice:
            "Save this configuration offline. Credentials and host identity must be configured before connecting; those interactions are being implemented.",
        save: "Save configuration",
        saving: "Saving…",
        cancel: "Cancel",
        validation: {
            required: "Complete all required fields",
            port: "SSH port must be an integer between 1 and 65535",
        },
    },
    fileBrowser: {
        refresh: "Refresh file tree",
        unavailable:
            "Real file access will be implemented in a later chapter",
        treeLabel: "{{name}} file tree",
        filesDemo:
            "Showing local file demonstration data for this tutorial",
        sftpDemo:
            "Showing remote file demonstration data for this tutorial",
    },
    agent: {
        title: "AI Assistant",
        notConnected: "No model connected",
        newConversation: "New conversation",
        history: "Conversation history",
        recentSessions: "Recent conversations",
        emptyTitle: "Let AI assist with remote tasks",
        emptyDescription:
            "AI will analyze server status, explain logs, and execute commands after governance and approval.",
        userMessage: "User message",
        assistantMessage: "AI assistant message",
        inputPlaceholder: "Describe the task you want AI to assist with",
        attach: "Add attachment",
        model: "Model",
        modelPlaceholder: "Spring AI (not connected)",
        send: "Send message",
        unavailable: "Available after Agent integration",
        governanceNotice:
            "All tool calls and commands must pass governance checks",
        suggestions: {
            serverStatus: "Check server status",
            errorLogs: "Analyze error logs",
            diskCleanup: "Generate a disk cleanup plan",
        },
    },
    sshSession: {
        title: "SSH session actions",
        hostTitle: "Host: {{name}}",
        connect: "Connect",
        connecting: "Connecting…",
        refresh: "Check status",
        refreshing: "Checking…",
        disconnect: "Disconnect",
        disconnecting: "Disconnecting…",
        observationNotice: "Status reflects the latest request. Check manually; no automatic reconnection.",
        terminalPending: "SSH sessions can now be managed; terminal input and output are not connected yet.",
        status: {
            CONNECTING: "Establishing session",
            CONNECTED: "SSH session connected",
            DISCONNECTING: "Closing session",
            DISCONNECTED: "No known session",
            FAILED: "Session action failed",
            UNKNOWN: "Session status needs verification",
        },
        errors: {
            configurationRequired: "Configure login credentials and verify the server identity, then connect manually.",
            sessionBusy: "Connection capacity is full or the session identifier is in use. Close unused connections before retrying.",
            credentialUnavailable: "Login credentials are unavailable. Check the OS keychain or credential storage.",
            hostKeyMismatch: "The server identity differs from the saved trust. Login was blocked. Verify through a trusted channel; do not overwrite trust blindly.",
            authenticationFailed: "The server rejected authentication. Check the login username and credentials.",
            hostNotFound: "The host configuration no longer exists. Refresh the host list.",
            failed: "The action did not succeed. Check the configuration and service status.",
            refreshFailed: "Session status could not be verified. The session ID was retained. Check the service and query again.",
            unknownConnection: "The connection outcome is unknown, so reconnecting is blocked. No session ID was received; a normal refresh cannot recover it. The backend session must be checked.",
            unknownDisconnection: "The disconnect outcome is unknown. The session ID was retained. Check its status before proceeding.",
        },
    },
    terminal: {
        workspace: "Terminal workspace",
        noHost: "Select a host",
        copy: "Copy terminal content",
        maximize: "Maximize terminal",
        more: "More terminal actions",
        unavailable: "Terminal interaction is currently unavailable",
        connected: "Connected",
        offline: "Not connected",
        offlineTitle: "No SSH session established for {{name}}",
        offlineDescription: "Establish an SSH session to use the terminal.",
    },
    settings: {
        title: "Settings",
        sections: {
            general: "General",
            appearance: "Appearance",
            terminal: "Terminal",
            about: "About",
        },
        general: {
            title: "General settings",
            description: "Manage general LinkSSH desktop behavior.",
            pending:
                "Session restoration settings will become available after the session lifecycle is implemented.",
        },
        appearance: {
            title: "Appearance",
            description: "Change the application theme and language.",
            theme: "Color theme",
            language: "Interface language",
        },
        terminal: {
            title: "Terminal",
            description:
                "Change the font and font size used by the terminal area.",
            fontFamily: "Font",
            fontSize: "Font size",
            fonts: {
                "system-mono": "System monospace",
                "cascadia-code": "Cascadia Code",
                "jetbrains-mono": "JetBrains Mono",
            },
        },
        about: {
            title: "About LinkSSH",
            description:
                "An AI SSH terminal for developers and operations engineers.",
            version: "Version",
            stack: "Technology stack",
        },
    },
    layout: {
        noPanelVisible: "No workspace panel is currently visible",
        resizeSidebar: "Resize left sidebar",
        resizeAssistant: "Resize AI assistant panel",
    },
} satisfies typeof zhCN;

export default enUS;
