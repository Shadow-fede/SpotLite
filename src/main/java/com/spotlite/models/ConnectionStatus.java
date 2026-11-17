package com.spotlite.models;

public sealed interface ConnectionStatus permits
        ConnectionStatus.Starting,
        ConnectionStatus.WaitingForConnect,
        ConnectionStatus.Connecting,
        ConnectionStatus.Connected,
        ConnectionStatus.Disconnected,
        ConnectionStatus.Error {

    record Starting() implements ConnectionStatus {
        @Override public String displayText() { return "Avvio in corso..."; }
    }

    record WaitingForConnect(String deviceName) implements ConnectionStatus {
        @Override public String displayText() { return "In attesa di connessione (" + deviceName + ")"; }
    }

    record Connecting(String user) implements ConnectionStatus {
        @Override public String displayText() { return "Connessione a Spotify (" + user + ")..."; }
    }

    record Connected(String user) implements ConnectionStatus {
        @Override public String displayText() { return "Connesso come: " + user; }
    }

    record Disconnected() implements ConnectionStatus {
        @Override public String displayText() { return "Disconnesso"; }
    }

    record Error(String message) implements ConnectionStatus {
        @Override public String displayText() { return "Errore: " + message; }
    }

    String displayText();

    default boolean isConnected() {
        return this instanceof Connected;
    }
}
