// Imported first by main.tsx: the empty-screen log (screenWatch.ts) starts before any other module of the application runs.
import { installScreenWatch } from './screenWatch';

export const screenLog = installScreenWatch();
