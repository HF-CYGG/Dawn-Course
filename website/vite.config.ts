import { resolve } from 'node:path';
import { defineConfig } from 'vite';

/**
 * Vite 多入口静态站点配置。
 * 使用相对路径（base: './'）以兼容任意子路径静态托管与离线目录部署；
 * matter-js 仅在用户主动触发“放假重力彩蛋”时动态加载，单独拆分 chunk。
 */
export default defineConfig({
  base: './',
  build: {
    outDir: 'dist',
    emptyOutDir: true,
    target: 'es2022',
    rollupOptions: {
      input: {
        main: resolve(__dirname, 'index.html'),
        notFound: resolve(__dirname, '404.html')
      },
      output: {
        manualChunks(id) {
          if (id.includes('matter-js')) return 'matter-easter-egg';
          if (id.includes('gsap')) return 'gsap-vendor';
          return undefined;
        }
      }
    }
  }
});
