import { Platform } from 'react-native';
import { requireOptionalNativeModule } from 'expo-modules-core';

const NativeAlarm = Platform.OS === 'android'
  ? requireOptionalNativeModule('FollowUpAlarm')
  : null;

export default NativeAlarm;
