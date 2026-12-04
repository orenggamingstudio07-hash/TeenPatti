"use client";

import { useEffect, useRef } from "react";

import { useAudioUnlocked, useWindowAudioActive } from "../lib/audioUnlock";

const INTRO_SOUND_SRC = "/sounds/Intro.mp3";
const INTRO_SOUND_VOLUME = 0.55;

function safelyStop(audio) {
  try {
    audio.pause();
    audio.currentTime = 0;
  } catch {}
}

/**
 * Plays Intro.mp3 once while the user is on the public menu and the window is active.
 * Immediately pauses when the game window/tab loses focus or visibility.
 */
export default function HomeIntroSound({ enabled = true }) {
  const isUnlocked = useAudioUnlocked();
  const isWindowActive = useWindowAudioActive();
  const audioRef = useRef(null);
  const playedRef = useRef(false);
  const pausedByWindowRef = useRef(false);

  useEffect(() => {
    if (!enabled) {
      return undefined;
    }

    const audio = new Audio(INTRO_SOUND_SRC);
    audio.preload = "auto";
    audio.volume = INTRO_SOUND_VOLUME;
    audioRef.current = audio;
    playedRef.current = false;
    pausedByWindowRef.current = false;

    return () => {
      safelyStop(audio);
      audio.src = "";
      audioRef.current = null;
      pausedByWindowRef.current = false;
    };
  }, [enabled]);

  useEffect(() => {
    const audio = audioRef.current;
    if (!audio) {
      return;
    }

    if (!isWindowActive) {
      if (!audio.paused && !audio.ended) {
        pausedByWindowRef.current = true;
        try {
          audio.pause();
        } catch {}
      }
      return;
    }

    if (!enabled) {
      return;
    }

    if (pausedByWindowRef.current && !audio.ended) {
      pausedByWindowRef.current = false;
      const resumePromise = audio.play();
      if (resumePromise?.catch) {
        resumePromise.catch(() => {});
      }
      return;
    }

    if (playedRef.current) {
      return;
    }

    safelyStop(audio);

    const playPromise = audio.play();

    if (playPromise?.then) {
      playPromise
        .then(() => {
          playedRef.current = true;
        })
        .catch(() => {});
      return;
    }

    playedRef.current = true;
  }, [enabled, isUnlocked, isWindowActive]);

  return null;
}
