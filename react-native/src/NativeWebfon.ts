import { TurboModuleRegistry, type CodegenTypes, type TurboModule } from 'react-native';

/**
 * The native module (ios/bridge/RCTWebfon.mm, android's WebfonModule.kt), index.ts's alone. React Native's codegen reads this file,
 * which is why it is published as source.
 */
export interface Spec extends TurboModule {
  start(providerId: string, domain: string, login: boolean): void;
  setScreen(title: string, url: string | null): void;
  open(): void;
  logout(): void;

  /** The SDK asks for the signed-in user's token, for `jkt`; `token` answers it. */
  readonly onToken: CodegenTypes.EventEmitter<{ id: number; jkt: string }>;
  token(id: number, token: string | null, failed: boolean): void;

  /** A widget's event, its payload as JSON. */
  readonly onWidget: CodegenTypes.EventEmitter<{ name: string; payload: string | null }>;
}

export default TurboModuleRegistry.getEnforcing<Spec>('Webfon');
