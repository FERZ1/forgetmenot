//! Звук звонка — в отдельном потоке: устройство вывода живёт, пока звонит.
//! Громкость нарастает за полминуты, как на телефоне.

use std::io::Cursor;
use std::path::{Path, PathBuf};
use std::sync::mpsc::{self, RecvTimeoutError, Sender};
use std::time::Duration;

const START_VOLUME: f32 = 0.35;
const VOLUME_STEP: f32 = 0.065;
const RAMP_INTERVAL: Duration = Duration::from_millis(1_000);

/// Будильник Windows — тот же звук, что у системных будильников.
pub const WINDOWS_ALARM: &str = r"C:\Windows\Media\Alarm01.wav";

#[derive(Clone, Debug, PartialEq)]
pub enum Sound {
    File(PathBuf),
    Beep,
}

enum Cmd {
    Play(Sound),
    Stop,
}

pub struct Audio {
    tx: Sender<Cmd>,
}

impl Audio {
    pub fn start() -> Audio {
        let (tx, rx) = mpsc::channel::<Cmd>();
        std::thread::Builder::new()
            .name("forgetmenot-audio".into())
            .spawn(move || {
                let mut playing: Option<(rodio::MixerDeviceSink, rodio::Player)> = None;
                let mut volume = START_VOLUME;
                loop {
                    let cmd = if playing.is_some() {
                        match rx.recv_timeout(RAMP_INTERVAL) {
                            Ok(cmd) => Some(cmd),
                            Err(RecvTimeoutError::Timeout) => None,
                            Err(RecvTimeoutError::Disconnected) => return,
                        }
                    } else {
                        match rx.recv() {
                            Ok(cmd) => Some(cmd),
                            Err(_) => return,
                        }
                    };
                    match cmd {
                        Some(Cmd::Play(sound)) => {
                            // Прежний звук закрыть до того, как открыть устройство заново.
                            drop(playing.take());
                            volume = START_VOLUME;
                            playing = open(&sound, volume);
                        }
                        Some(Cmd::Stop) => playing = None,
                        None => {
                            if let Some((_, player)) = &playing {
                                volume = (volume + VOLUME_STEP).min(1.0);
                                player.set_volume(volume);
                            }
                        }
                    }
                }
            })
            .expect("поток звука запускается");
        Audio { tx }
    }

    pub fn play(&self, sound: Sound) {
        let _ = self.tx.send(Cmd::Play(sound));
    }

    pub fn stop(&self) {
        let _ = self.tx.send(Cmd::Stop);
    }
}

fn open(sound: &Sound, volume: f32) -> Option<(rodio::MixerDeviceSink, rodio::Player)> {
    let mut sink = match rodio::DeviceSinkBuilder::open_default_sink() {
        Ok(sink) => sink,
        Err(e) => {
            log::warn!("звук не включился: {e}");
            return None;
        }
    };
    sink.log_on_drop(false);
    let bytes = match sound {
        Sound::File(path) => std::fs::read(path).unwrap_or_else(|e| {
            log::warn!("файл звонка не прочитан ({}): {e}", path.display());
            beep_wav()
        }),
        Sound::Beep => beep_wav(),
    };
    let decoder = match rodio::Decoder::new_looped(Cursor::new(bytes)) {
        Ok(d) => d,
        Err(e) => {
            log::warn!("файл звонка не разобран: {e}");
            rodio::Decoder::new_looped(Cursor::new(beep_wav())).ok()?
        }
    };
    let player = rodio::Player::connect_new(sink.mixer());
    player.set_volume(volume);
    player.append(decoder);
    Some((sink, player))
}

/// Звук по настройкам: свой файл, будильник Windows или свой сигнал, если файла нет.
pub fn resolve(mode: fmn_core::settings::SoundMode, custom: Option<&str>) -> Option<Sound> {
    use fmn_core::settings::SoundMode;
    match mode {
        SoundMode::Silent => None,
        SoundMode::Custom => match custom.map(Path::new) {
            Some(path) if path.is_file() => Some(Sound::File(path.to_path_buf())),
            _ => Some(default_sound()),
        },
        SoundMode::Default => Some(default_sound()),
    }
}

fn default_sound() -> Sound {
    let alarm = Path::new(WINDOWS_ALARM);
    if alarm.is_file() {
        Sound::File(alarm.to_path_buf())
    } else {
        Sound::Beep
    }
}

/// Свой сигнал: три коротких «пи», пауза — и по кругу. Собирается на лету,
/// поэтому от наличия звуков Windows не зависит.
pub fn beep_wav() -> Vec<u8> {
    const RATE: u32 = 44_100;
    let mut samples: Vec<i16> = Vec::new();
    let tone = |freq: f32, ms: u32, samples: &mut Vec<i16>| {
        let n = RATE * ms / 1000;
        let fade = (RATE / 200).min(n / 2); // 5 мс — без щелчков на краях
        for i in 0..n {
            let t = i as f32 / RATE as f32;
            let edge = (i.min(n - 1 - i) as f32 / fade.max(1) as f32).min(1.0);
            let value = (t * freq * std::f32::consts::TAU).sin() * 0.6 * edge;
            samples.push((value * i16::MAX as f32) as i16);
        }
    };
    let silence = |ms: u32, samples: &mut Vec<i16>| samples.extend(std::iter::repeat_n(0i16, (RATE * ms / 1000) as usize));
    tone(880.0, 150, &mut samples);
    silence(100, &mut samples);
    tone(880.0, 150, &mut samples);
    silence(100, &mut samples);
    tone(1175.0, 260, &mut samples);
    silence(850, &mut samples);

    let data_len = (samples.len() * 2) as u32;
    let mut wav = Vec::with_capacity(44 + data_len as usize);
    wav.extend_from_slice(b"RIFF");
    wav.extend_from_slice(&(36 + data_len).to_le_bytes());
    wav.extend_from_slice(b"WAVEfmt ");
    wav.extend_from_slice(&16u32.to_le_bytes()); // размер блока fmt
    wav.extend_from_slice(&1u16.to_le_bytes()); // PCM
    wav.extend_from_slice(&1u16.to_le_bytes()); // моно
    wav.extend_from_slice(&RATE.to_le_bytes());
    wav.extend_from_slice(&(RATE * 2).to_le_bytes()); // байт в секунду
    wav.extend_from_slice(&2u16.to_le_bytes()); // байт на отсчёт
    wav.extend_from_slice(&16u16.to_le_bytes()); // бит на отсчёт
    wav.extend_from_slice(b"data");
    wav.extend_from_slice(&data_len.to_le_bytes());
    for s in samples {
        wav.extend_from_slice(&s.to_le_bytes());
    }
    wav
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn beep_is_a_valid_wav() {
        let wav = beep_wav();
        assert_eq!(&wav[0..4], b"RIFF");
        assert!(rodio::Decoder::new(Cursor::new(wav)).is_ok());
    }
}
