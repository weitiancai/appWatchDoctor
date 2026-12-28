export const METRIC_LABELS: Record<string, { name: string; unit: string; precision: number }> = {
  resting_heart_rate: { name: '静息心率', unit: 'bpm', precision: 0 },
  hrv_sdnn: { name: 'HRV', unit: 'ms', precision: 0 },
  heart_rate: { name: '心率', unit: 'bpm', precision: 0 },
  oxygen_saturation: { name: '血氧', unit: '%', precision: 1 },
  respiratory_rate: { name: '呼吸频率', unit: '次/分', precision: 1 },
  sleep_asleep_min: { name: '睡眠时长', unit: '分钟', precision: 0 },
  sleep_deep_min: { name: '深睡', unit: '分钟', precision: 0 },
  sleep_rem_min: { name: 'REM', unit: '分钟', precision: 0 },
  sleep_efficiency: { name: '睡眠效率', unit: '%', precision: 0 },
  step_count: { name: '步数', unit: '步', precision: 0 },
  active_energy: { name: '活动能量', unit: 'kcal', precision: 0 },
  vo2_max: { name: 'VO₂max', unit: 'mL/kg/min', precision: 1 },
  weight_kg: { name: '体重', unit: 'kg', precision: 1 },
  body_fat_pct: { name: '体脂率', unit: '%', precision: 1 },
  lean_mass_kg: { name: '去脂体重', unit: 'kg', precision: 1 },
  bmi: { name: 'BMI', unit: '', precision: 1 },
  waist_cm: { name: '腰围', unit: 'cm', precision: 1 },
  distance_km: { name: '距离', unit: 'km', precision: 2 },
  exercise_minutes: { name: '锻炼分钟', unit: '分钟', precision: 0 },
  flights_climbed: { name: '爬楼', unit: '层', precision: 0 },
  wrist_temp_c: { name: '手腕温度', unit: '°C', precision: 2 },
  atrial_fibrillation_burden: { name: '房颤负荷', unit: '%', precision: 1 },
  audio_exposure: { name: '环境噪音', unit: 'dB', precision: 0 },
  headphone_audio: { name: '耳机音量', unit: 'dB', precision: 0 },
  basal_energy: { name: '基础能量', unit: 'kcal', precision: 0 },
  walking_heart_rate: { name: '步行心率', unit: 'bpm', precision: 0 },
  heart_rate_recovery: { name: '心率恢复', unit: 'bpm', precision: 0 },
  breathing_disturbances: { name: '睡眠呼吸紊乱', unit: '次/小时', precision: 1 },
  blood_glucose: { name: '血糖', unit: 'mmol/L', precision: 1 },
  systolic: { name: '收缩压', unit: 'mmHg', precision: 0 },
  diastolic: { name: '舒张压', unit: 'mmHg', precision: 0 }
}

export function metricLabel(code: string): { name: string; unit: string; precision: number } {
  return METRIC_LABELS[code] || { name: code, unit: '', precision: 1 }
}

export const TREND_METRICS = [
  'resting_heart_rate', 'hrv_sdnn', 'oxygen_saturation', 'respiratory_rate', 'heart_rate',
  'sleep_asleep_min', 'sleep_deep_min', 'sleep_rem_min', 'sleep_efficiency',
  'vo2_max', 'step_count', 'active_energy', 'exercise_minutes', 'distance_km',
  'weight_kg', 'body_fat_pct', 'waist_cm', 'wrist_temp_c'
]

export const GOAL_METRICS = ['weight_kg', 'body_fat_pct', 'waist_cm', 'resting_heart_rate', 'vo2_max', 'body_fat_pct', 'lean_mass_kg', 'step_count']

export const MANUAL_METRICS = [
  { code: 'weight_kg', name: '体重 (kg)' },
  { code: 'body_fat_pct', name: '体脂率 (%)' },
  { code: 'waist_cm', name: '腰围 (cm)' },
  { code: 'skeletal_muscle_kg', name: '骨骼肌量 (kg)' },
  { code: 'blood_glucose', name: '血糖 (mmol/L)' },
  { code: 'systolic', name: '收缩压 (mmHg)' },
  { code: 'diastolic', name: '舒张压 (mmHg)' },
  { code: 'resting_heart_rate', name: '静息心率 (bpm)' }
]

export const WEEKDAYS = ['周一', '周二', '周三', '周四', '周五', '周六', '周日']
