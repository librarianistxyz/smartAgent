package com.smartscanner.app;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public class BluetoothClient {
    private static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb");
    private static final int DEFAULT_CHANNEL = 1;

    private BluetoothSocket socket;
    private OutputStream out;
    private BufferedReader in;
    private String connectedAddress;
    private String connectedName;

    public static List<BluetoothDevice> getPairedDevices() {
        List<BluetoothDevice> list = new ArrayList<>();
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null || !adapter.isEnabled()) {
            return list;
        }
        try {
            @SuppressLint("MissingPermission")
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded != null) {
                list.addAll(bonded);
            }
        } catch (SecurityException ignored) {
        }
        return list;
    }

    public boolean isConnected() {
        return socket != null && socket.isConnected() && out != null;
    }

    public String getConnectedName() {
        return connectedName;
    }

    public String getConnectedAddress() {
        return connectedAddress;
    }

    @SuppressLint("MissingPermission")
    public synchronized boolean connect(String macAddress) {
        close();
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null || !adapter.isEnabled() || macAddress == null || macAddress.isEmpty()) {
            return false;
        }
        try {
            BluetoothDevice device = adapter.getRemoteDevice(macAddress);
            BluetoothSocket s = null;
            try {
                adapter.cancelDiscovery();
            } catch (SecurityException ignored) {
            }

            // 1. Standard SPP UUID via SDP
            try {
                s = device.createRfcommSocketToServiceRecord(SPP_UUID);
                s.connect();
            } catch (Exception firstErr) {
                safeClose(s);
                s = null;
            }

            // 2. Direct RFCOMM channel 1 fallback (BlueZ 5 without sdptool compat)
            if (s == null) {
                Method m = device.getClass().getMethod("createRfcommSocket", int.class);
                s = (BluetoothSocket) m.invoke(device, DEFAULT_CHANNEL);
                s.connect();
            }

            socket = s;
            out = socket.getOutputStream();
            in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            connectedAddress = macAddress;
            try {
                connectedName = device.getName();
            } catch (SecurityException ignored) {
                connectedName = macAddress;
            }
            return true;
        } catch (Exception e) {
            close();
            return false;
        }
    }

    public synchronized String sendJsonLine(String jsonLine) {
        if (!isConnected()) {
            return "ERR:bt not connected";
        }
        try {
            byte[] data = (jsonLine + "\n").getBytes(StandardCharsets.UTF_8);
            out.write(data);
            out.flush();
            if (in != null) {
                String resp = in.readLine();
                return resp != null ? resp : "{\"ok\":true}";
            }
            return "{\"ok\":true}";
        } catch (IOException e) {
            close();
            return "ERR:" + e.getMessage();
        }
    }

    public synchronized void close() {
        safeClose(socket);
        socket = null;
        out = null;
        in = null;
    }

    private static void safeClose(BluetoothSocket s) {
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }
}
