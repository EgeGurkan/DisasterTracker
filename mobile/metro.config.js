// Ortak kural kodunu (../shared) mobil pakete dahil eder.
const { getDefaultConfig } = require('expo/metro-config');
const path = require('path');

const config = getDefaultConfig(__dirname);
config.watchFolders = [path.resolve(__dirname, '../shared'), path.resolve(__dirname, '../server/src/sources'), path.resolve(__dirname, '../web/src')];
config.resolver.nodeModulesPaths = [path.resolve(__dirname, 'node_modules')];
module.exports = config;
