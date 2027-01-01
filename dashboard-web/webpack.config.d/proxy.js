config.devServer = config.devServer || {};
config.devServer.port = 8080;
config.devServer.proxy = [
  {
    context: ['/api'],
    target: 'http://127.0.0.1:8790',
    changeOrigin: true,
  },
];
