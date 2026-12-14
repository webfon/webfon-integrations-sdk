import { Webfon } from '@webfon/react-native';
import { registerRootComponent } from 'expo';
import { useEffect, useState } from 'react';
import { Button, Modal, StyleSheet, Text, View } from 'react-native';

// A provider of Webfon's test environment (webfon.dev), the "Webfon Demo" widget: the native socket opens while its Engage is on.
Webfon.domain = 'webfon.dev';
Webfon.onEvent((name, payload) => console.log('Webfon event:', name, payload));
Webfon.start('01a20ee5-c614-78a7-806b-5840c594081a');

function App() {
  const [screen, setScreen] = useState('Home');
  const [menu, setMenu] = useState(false);

  useEffect(() => Webfon.setScreen(screen, `https://example.com/${screen.toLowerCase()}`), [screen]);

  return (
    <View style={styles.screen}>
      <Text style={styles.title}>{screen}</Text>
      {['Home', 'Products', 'Orders'].map((name) => (
        <Button key={name} title={name} onPress={() => setScreen(name)} />
      ))}
      <Button title="Talk to us" onPress={Webfon.open} />
      <Button title="Menu" onPress={() => setMenu(true)} />
      <Button title="Sign out of Webfon" onPress={Webfon.logout} />
      <Modal visible={menu} animationType="slide" onRequestClose={() => setMenu(false)}>
        <View style={styles.screen}>
          <Button
            title="Talk to us, from a menu"
            onPress={() => {
              setMenu(false);
              Webfon.open();
            }}
          />
        </View>
      </Modal>
    </View>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1, justifyContent: 'center', gap: 12, padding: 24, backgroundColor: '#ffd9a0' },
  title: { fontSize: 24, textAlign: 'center' },
});

registerRootComponent(App);
