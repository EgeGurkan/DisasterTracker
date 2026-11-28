// APK, web arayüzüyle birebir aynı olsun diye derlenmiş web sürümünü (assets/web/index.html) gösterir.
// CI, web'i `build:github` ile tek dosya olarak üretip Android assets klasörüne kopyalar.
import React, { useEffect, useRef } from 'react';
import { BackHandler, StatusBar, StyleSheet, View } from 'react-native';
import { WebView } from 'react-native-webview';

const SOURCE = { uri: 'file:///android_asset/web/index.html' };

export default function WebApp() {
  const ref = useRef<WebView>(null);
  const canGoBack = useRef(false);
  useEffect(() => {
    const sub = BackHandler.addEventListener('hardwareBackPress', () => {
      if (canGoBack.current) { ref.current?.goBack(); return true; }
      return false;
    });
    return () => sub.remove();
  }, []);
  return (
    <View style={styles.root}>
      <StatusBar barStyle="light-content" backgroundColor="#0A1324" />
      <WebView
        ref={ref}
        source={SOURCE}
        originWhitelist={['*']}
        allowFileAccess
        allowUniversalAccessFromFileURLs
        javaScriptEnabled
        domStorageEnabled
        geolocationEnabled
        setSupportMultipleWindows={false}
        onNavigationStateChange={(s) => { canGoBack.current = s.canGoBack; }}
        style={styles.web}
      />
    </View>
  );
}

const styles = StyleSheet.create({ root: { flex: 1, backgroundColor: '#0A1324' }, web: { flex: 1, backgroundColor: '#0A1324' } });
