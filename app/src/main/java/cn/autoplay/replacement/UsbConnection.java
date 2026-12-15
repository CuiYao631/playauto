package cn.autoplay.replacement;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.util.Log;

import java.io.IOException;
import java.util.Collections;
import java.util.Map;

public final class UsbConnection implements UsbTransport {
    private static final String TAG = "AutoPlayUsb";
    private final UsbDeviceConnection connection;
    private final UsbInterface usbInterface;
    private final UsbEndpoint inputEndpoint;
    private final UsbEndpoint outputEndpoint;

    private UsbConnection(
            UsbDeviceConnection connection,
            UsbInterface usbInterface,
            UsbEndpoint inputEndpoint,
            UsbEndpoint outputEndpoint) {
        this.connection = connection;
        this.usbInterface = usbInterface;
        this.inputEndpoint = inputEndpoint;
        this.outputEndpoint = outputEndpoint;
    }

    // Older USB services can return a null map while starting up or after a binder failure.
    static Map<String, UsbDevice> devices(UsbManager manager) {
        if (manager != null) {
            try {
                Map<String, UsbDevice> devices = manager.getDeviceList();
                if (devices != null) return devices;
            } catch (RuntimeException error) {
                Log.w(TAG, "USB 设备枚举失败", error);
            }
        }
        return Collections.emptyMap();
    }

    static boolean hasPermission(UsbManager manager, UsbDevice device) {
        if (manager == null || device == null) return false;
        try {
            return manager.hasPermission(device);
        } catch (RuntimeException error) {
            Log.w(TAG, "无法确认 USB 权限", error);
            return false;
        }
    }

    public static UsbConnection open(UsbManager manager, UsbDevice device) throws IOException {
        UsbInterface selectedInterface = null;
        UsbEndpoint inputEndpoint = null;
        UsbEndpoint outputEndpoint = null;

        for (int interfaceIndex = 0; interfaceIndex < device.getInterfaceCount(); interfaceIndex++) {
            UsbInterface candidate = device.getInterface(interfaceIndex);
            UsbEndpoint candidateInput = null;
            UsbEndpoint candidateOutput = null;

            for (int endpointIndex = 0; endpointIndex < candidate.getEndpointCount(); endpointIndex++) {
                UsbEndpoint endpoint = candidate.getEndpoint(endpointIndex);
                if (endpoint.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) {
                    continue;
                }
                if (endpoint.getDirection() == UsbConstants.USB_DIR_IN) {
                    candidateInput = endpoint;
                } else if (endpoint.getDirection() == UsbConstants.USB_DIR_OUT) {
                    candidateOutput = endpoint;
                }
            }

            if (candidateInput != null && candidateOutput != null) {
                selectedInterface = candidate;
                inputEndpoint = candidateInput;
                outputEndpoint = candidateOutput;
                break;
            }
        }

        if (selectedInterface == null) {
            throw new IOException("No interface has both bulk IN and bulk OUT endpoints.");
        }

        UsbDeviceConnection connection = manager.openDevice(device);
        if (connection == null) {
            throw new IOException("Android could not open the USB device.");
        }
        try {
            if (!connection.claimInterface(selectedInterface, true)) {
                throw new IOException("Could not claim USB interface " + selectedInterface.getId() + ".");
            }
        } catch (IOException | RuntimeException failure) {
            connection.close();
            throw failure;
        }

        return new UsbConnection(connection, selectedInterface, inputEndpoint, outputEndpoint);
    }

    public int getInterfaceId() {
        return usbInterface.getId();
    }

    public UsbEndpoint getInputEndpoint() {
        return inputEndpoint;
    }

    public UsbEndpoint getOutputEndpoint() {
        return outputEndpoint;
    }

    public int bulkRead(byte[] buffer, int offset, int length, int timeoutMillis) throws IOException {
        return transfer(inputEndpoint, buffer, offset, length, timeoutMillis);
    }

    public int bulkWrite(byte[] buffer, int offset, int length, int timeoutMillis) throws IOException {
        return transfer(outputEndpoint, buffer, offset, length, timeoutMillis);
    }

    private int transfer(UsbEndpoint endpoint, byte[] buffer, int offset, int length, int timeout)
            throws IOException {
        try {
            return connection.bulkTransfer(endpoint, buffer, offset, length, timeout);
        } catch (RuntimeException failure) {
            throw new IOException("USB 通道传输失败", failure);
        }
    }

    @Override public String name() { return "Android USB"; }

    @Override
    public void close() {
        try {
            connection.releaseInterface(usbInterface);
        } finally {
            connection.close();
        }
    }
}
