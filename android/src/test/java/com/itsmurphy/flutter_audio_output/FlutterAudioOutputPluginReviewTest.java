package com.itsmurphy.flutter_audio_output;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.robolectric.Shadows.shadowOf;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Looper;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import io.flutter.embedding.engine.plugins.FlutterPlugin;
import io.flutter.plugin.common.BinaryMessenger;
import io.flutter.plugin.common.MethodCall;
import io.flutter.plugin.common.MethodChannel;
import io.flutter.plugin.common.StandardMethodCodec;

/**
 * Review tests for PR #8/#9: covers paths the PR's own suites leave untested
 * (event wiring, legacy queries, device mapping/preference, Bluetooth timeout).
 */
@RunWith(RobolectricTestRunner.class)
public class FlutterAudioOutputPluginReviewTest {
  private static final String CHANNEL = "flutter_audio_output";

  private AudioManager audioManager;
  private Context context;
  private BinaryMessenger messenger;
  private FlutterPlugin.FlutterPluginBinding binding;
  private FlutterAudioOutputPlugin plugin;

  @Before
  public void setUp() {
    audioManager = mock(AudioManager.class);
    context = mock(Context.class);
    messenger = mock(BinaryMessenger.class);
    when(context.getSystemService(Context.AUDIO_SERVICE)).thenReturn(audioManager);
    binding = mock(FlutterPlugin.FlutterPluginBinding.class);
    when(binding.getApplicationContext()).thenReturn(context);
    when(binding.getBinaryMessenger()).thenReturn(messenger);
    plugin = new FlutterAudioOutputPlugin();
  }

  // ---- helpers ----

  private static AudioDeviceInfo device(int type, int id) {
    AudioDeviceInfo info = mock(AudioDeviceInfo.class);
    when(info.getType()).thenReturn(type);
    when(info.getId()).thenReturn(id);
    return info;
  }

  private void stubOutputs(AudioDeviceInfo... outputs) {
    when(audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)).thenReturn(outputs);
  }

  private Object callAndGet(String method) {
    MethodChannel.Result r = mock(MethodChannel.Result.class);
    plugin.onMethodCall(new MethodCall(method, null), r);
    ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
    verify(r).success(captor.capture());
    return captor.getValue();
  }

  /** Methods the plugin sent to Dart over the channel, decoded in order. */
  private List<String> methodsSentToDart() {
    ArgumentCaptor<ByteBuffer> captor = ArgumentCaptor.forClass(ByteBuffer.class);
    verify(messenger, atLeast(0)).send(eq(CHANNEL), captor.capture(), any());
    List<String> out = new ArrayList<>();
    for (ByteBuffer b : captor.getAllValues()) {
      b.rewind();
      out.add(StandardMethodCodec.INSTANCE.decodeMethodCall(b).method);
    }
    return out;
  }

  private static List<String> entry(String name, int port) {
    return Arrays.asList(name, String.valueOf(port));
  }

  // ---- basic dispatch ----

  @Test
  @Config(sdk = 34)
  public void unknownMethodIsNotImplemented() {
    stubOutputs();
    plugin.onAttachedToEngine(binding);
    MethodChannel.Result r = mock(MethodChannel.Result.class);
    plugin.onMethodCall(new MethodCall("doesNotExist", null), r);
    verify(r).notImplemented();
  }

  @Test
  @Config(sdk = 34)
  public void platformVersionHasAndroidPrefix() {
    stubOutputs();
    plugin.onAttachedToEngine(binding);
    assertTrue(((String) callAndGet("getPlatformVersion")).startsWith("Android "));
  }

  // ---- event wiring API 23+ (AudioDeviceCallback) ----

  @Test
  @Config(sdk = 34)
  public void api23PlusRegistersDeviceCallbackNotHeadsetReceiver() {
    stubOutputs();
    plugin.onAttachedToEngine(binding);
    verify(audioManager).registerAudioDeviceCallback(any(AudioDeviceCallback.class), any());
    verify(context, never()).registerReceiver(any(), any(IntentFilter.class));
  }

  @Test
  @Config(sdk = 34)
  public void deviceAddedAndRemovedNotifyDart() {
    stubOutputs();
    plugin.onAttachedToEngine(binding);
    ArgumentCaptor<AudioDeviceCallback> cb = ArgumentCaptor.forClass(AudioDeviceCallback.class);
    verify(audioManager).registerAudioDeviceCallback(cb.capture(), any());

    cb.getValue().onAudioDevicesAdded(new AudioDeviceInfo[0]);
    cb.getValue().onAudioDevicesRemoved(new AudioDeviceInfo[0]);
    shadowOf(Looper.getMainLooper()).idle();

    assertEquals(Arrays.asList("inputChanged", "inputChanged"), methodsSentToDart());
  }

  @Test
  @Config(sdk = 34)
  public void detachUnregistersCallbackAndSendsNothingAfterwards() {
    stubOutputs();
    plugin.onAttachedToEngine(binding);
    ArgumentCaptor<AudioDeviceCallback> cb = ArgumentCaptor.forClass(AudioDeviceCallback.class);
    verify(audioManager).registerAudioDeviceCallback(cb.capture(), any());

    plugin.onDetachedFromEngine(binding);
    verify(audioManager).unregisterAudioDeviceCallback(cb.getValue());

    // A late callback after detach must not crash or reach Dart.
    cb.getValue().onAudioDevicesAdded(new AudioDeviceInfo[0]);
    shadowOf(Looper.getMainLooper()).idle();
    assertEquals(Collections.emptyList(), methodsSentToDart());
  }

  // ---- event wiring API 21/22 (headset broadcast) ----

  @Test
  @Config(sdk = 21)
  public void api21UsesHeadsetPlugReceiverAndFiltersActions() {
    plugin.onAttachedToEngine(binding);
    ArgumentCaptor<BroadcastReceiver> rc = ArgumentCaptor.forClass(BroadcastReceiver.class);
    ArgumentCaptor<IntentFilter> fc = ArgumentCaptor.forClass(IntentFilter.class);
    verify(context).registerReceiver(rc.capture(), fc.capture());
    assertTrue(fc.getValue().hasAction(AudioManager.ACTION_HEADSET_PLUG));

    rc.getValue().onReceive(context, new Intent("some.other.ACTION"));
    assertEquals(Collections.emptyList(), methodsSentToDart());

    rc.getValue().onReceive(context, new Intent(AudioManager.ACTION_HEADSET_PLUG));
    assertEquals(Collections.singletonList("inputChanged"), methodsSentToDart());

    plugin.onDetachedFromEngine(binding);
    verify(context).unregisterReceiver(rc.getValue());
  }

  @Test
  @Config(sdk = 21)
  @SuppressWarnings("deprecation")
  public void api21AvailableInputsUseLegacyFlags() {
    plugin.onAttachedToEngine(binding);
    assertEquals(
        Arrays.asList(entry("Receiver", 1), entry("Speaker", 2)), callAndGet("getAvailableInputs"));

    when(audioManager.isWiredHeadsetOn()).thenReturn(true);
    when(audioManager.isBluetoothScoOn()).thenReturn(true);
    assertEquals(
        Arrays.asList(
            entry("Receiver", 1), entry("Speaker", 2), entry("Headset", 3), entry("Bluetooth", 4)),
        callAndGet("getAvailableInputs"));
  }

  // ---- legacy queries (API 23-30) ----

  @Test
  @Config(sdk = 28)
  @SuppressWarnings("deprecation")
  public void legacyCurrentOutputPriority() {
    stubOutputs();
    plugin.onAttachedToEngine(binding);
    assertEquals(entry("Receiver", 1), callAndGet("getCurrentOutput"));

    stubOutputs(device(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, 3));
    assertEquals(entry("Headset", 3), callAndGet("getCurrentOutput"));

    when(audioManager.isBluetoothScoOn()).thenReturn(true);
    assertEquals(entry("Bluetooth", 4), callAndGet("getCurrentOutput"));

    when(audioManager.isSpeakerphoneOn()).thenReturn(true);
    assertEquals(entry("Speaker", 2), callAndGet("getCurrentOutput"));
  }

  @Test
  @Config(sdk = 28)
  public void legacyAvailableInputsReflectOutputs() {
    stubOutputs();
    plugin.onAttachedToEngine(binding);
    assertEquals(
        Arrays.asList(entry("Receiver", 1), entry("Speaker", 2)), callAndGet("getAvailableInputs"));

    stubOutputs(
        device(AudioDeviceInfo.TYPE_WIRED_HEADSET, 3),
        device(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, 4));
    assertEquals(
        Arrays.asList(
            entry("Receiver", 1), entry("Speaker", 2), entry("Headset", 3), entry("Bluetooth", 4)),
        callAndGet("getAvailableInputs"));
  }

  @Test
  @Config(sdk = 28)
  @SuppressWarnings("deprecation")
  public void legacyHeadphonesWithWiredDeviceSucceedsImmediately() {
    stubOutputs(device(AudioDeviceInfo.TYPE_WIRED_HEADSET, 3));
    plugin.onAttachedToEngine(binding);

    assertEquals(true, callAndGet("changeToHeadphones"));
    verify(audioManager).setMode(AudioManager.MODE_IN_COMMUNICATION);
    verify(audioManager).setSpeakerphoneOn(false);
    verify(audioManager).setBluetoothScoOn(false);
  }

  // ---- modern (API 31+) mapping, preference and timeout ----

  @Test
  @Config(sdk = 34)
  public void modernAvailableInputsMapUsbAndHearingAidAndOmitMissingEarpiece() {
    // Tablet-like device: no earpiece; USB headset and hearing aid present.
    AudioDeviceInfo hearingAid = device(AudioDeviceInfo.TYPE_HEARING_AID, 7);
    AudioDeviceInfo usb = device(AudioDeviceInfo.TYPE_USB_HEADSET, 6);
    AudioDeviceInfo speaker = device(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, 2);
    AudioDeviceInfo wiredOut = device(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, 8);
    when(audioManager.getAvailableCommunicationDevices())
        .thenReturn(Arrays.asList(hearingAid, usb, speaker));
    stubOutputs(wiredOut);
    plugin.onAttachedToEngine(binding);

    // Sorted by port, de-duplicated, receiver absent.
    assertEquals(
        Arrays.asList(entry("Speaker", 2), entry("Headset", 3), entry("Bluetooth", 4)),
        callAndGet("getAvailableInputs"));
  }

  @Test
  @Config(sdk = 34)
  public void modernHeadphonesPreferWiredHeadsetOverUsb() {
    AudioDeviceInfo usb = device(AudioDeviceInfo.TYPE_USB_HEADSET, 6);
    AudioDeviceInfo wired = device(AudioDeviceInfo.TYPE_WIRED_HEADSET, 3);
    when(audioManager.getAvailableCommunicationDevices()).thenReturn(Arrays.asList(usb, wired));
    when(audioManager.setCommunicationDevice(any())).thenReturn(true);
    stubOutputs();
    plugin.onAttachedToEngine(binding);

    plugin.onMethodCall(
        new MethodCall("changeToHeadphones", null), mock(MethodChannel.Result.class));
    verify(audioManager).setCommunicationDevice(wired);
    verify(audioManager, never()).setCommunicationDevice(usb);
  }

  @Test
  @Config(sdk = 34)
  public void modernCurrentOutputMapsBluetoothLeAndUsb() {
    stubOutputs();
    plugin.onAttachedToEngine(binding);
    AudioDeviceInfo ble = device(AudioDeviceInfo.TYPE_BLE_HEADSET, 9);
    AudioDeviceInfo usb = device(AudioDeviceInfo.TYPE_USB_DEVICE, 10);
    when(audioManager.getCommunicationDevice()).thenReturn(ble);
    assertEquals(entry("Bluetooth", 4), callAndGet("getCurrentOutput"));
    when(audioManager.getCommunicationDevice()).thenReturn(usb);
    assertEquals(entry("Headset", 3), callAndGet("getCurrentOutput"));
  }

  @Test
  @Config(sdk = 34)
  public void modernBluetoothWaitsForLongTimeoutNotShortOne() {
    AudioDeviceInfo bt = device(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, 5);
    when(audioManager.getAvailableCommunicationDevices()).thenReturn(Collections.singletonList(bt));
    when(audioManager.setCommunicationDevice(any())).thenReturn(true);
    when(audioManager.getCommunicationDevice()).thenReturn(null);
    stubOutputs();
    plugin.onAttachedToEngine(binding);

    MethodChannel.Result r = mock(MethodChannel.Result.class);
    plugin.onMethodCall(new MethodCall("changeToBluetooth", null), r);

    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6));
    verify(r, never()).success(any());

    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(25));
    verify(r).success(false);
    verify(audioManager).clearCommunicationDevice();
  }

  @Test
  @Config(sdk = 34)
  public void modernBluetoothSucceedsIfRouteConfirmedByTimeoutCheck() {
    // Listener never fires, but the device is active when the timeout checks.
    AudioDeviceInfo bt = device(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, 5);
    when(audioManager.getAvailableCommunicationDevices()).thenReturn(Collections.singletonList(bt));
    when(audioManager.setCommunicationDevice(any())).thenReturn(true);
    when(audioManager.getCommunicationDevice()).thenReturn(null, bt);
    stubOutputs();
    plugin.onAttachedToEngine(binding);

    MethodChannel.Result r = mock(MethodChannel.Result.class);
    plugin.onMethodCall(new MethodCall("changeToBluetooth", null), r);
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31));

    verify(r).success(true);
    verify(audioManager, never()).clearCommunicationDevice();
  }

  @Test
  @Config(sdk = 34)
  public void releaseAlwaysAnswersNullAndNotifiesDart() {
    when(audioManager.getAvailableCommunicationDevices()).thenReturn(Collections.emptyList());
    stubOutputs();
    plugin.onAttachedToEngine(binding);

    MethodChannel.Result r = mock(MethodChannel.Result.class);
    plugin.onMethodCall(new MethodCall("release", null), r);
    verify(r).success(null);
    verify(audioManager, never()).setMode(anyInt());
    assertEquals(Collections.singletonList("inputChanged"), methodsSentToDart());
  }
}
