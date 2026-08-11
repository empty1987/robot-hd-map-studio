import { create } from "zustand";

export type ChunkLoadStatus = "pending" | "loading" | "loaded" | "failed";

interface LoadingStatsState {
  chunkStatus: Record<string, ChunkLoadStatus>;
  setChunkStatus: (chunkId: string, status: ChunkLoadStatus) => void;
  reset: () => void;
}

export const useLoadingStatsStore = create<LoadingStatsState>((set) => ({
  chunkStatus: {},
  setChunkStatus: (chunkId, status) =>
    set((state) => ({ chunkStatus: { ...state.chunkStatus, [chunkId]: status } })),
  reset: () => set({ chunkStatus: {} }),
}));
