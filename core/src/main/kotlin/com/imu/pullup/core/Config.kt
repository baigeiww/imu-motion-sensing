package com.imu.pullup.core

/** All device timing, physical gates and coaching heuristics. Durations are seconds. */
data class Config(
    val outputHz: Double = 10.0,         // Set to actual BLE rate, nominal packet interval.
    val clockGain: Double = 0.25,        // Fraction of receive-time error corrected per batch.
    val calibrationSec: Double = 2.0,   // Quiet hang window.
    val gravityToleranceG: Double = 0.15, // Allowed deviation from 1 g at rest.
    val maxNoiseG: Double = 0.06,       // RMS vector variation during calibration.
    val maxRestDps: Double = 25.0,        // RMS angular speed during calibration.
    val gapSec: Double = 0.55,           // Discard partial movements across data gaps.
    val restSec: Double = 7.0,           // Reset set index and personal references.
    val fusionSec: Double = 0.6,         // Maximum end-time mismatch and single-stream hold.
    val gravitySec: Double = 0.35,       // Gravity direction low-pass time constant.
    val filterSec: Double = 0.06,        // Acceleration smoother time constant.
    val noiseMultiplier: Double = 1.6,   // Start threshold in calibration RMS units.
    val restSpeedMps: Double = 0.1,      // Residual velocity below this in a quiet moment is integration tail, not an ascent.
    val minPhaseSec: Double = 0.15,      // Shortest believable ascent or descent.
    val minRepSec: Double = 1.05,        // Reject step cadence.
    val maxRepSec: Double = 6.0,         // Bound integration time.
    val minTravelM: Double = 0.03,       // Reject belt taps and normal walking excursions.
    val maxTravelM: Double = 1.1,        // Reject implausible displacement.
    val returnFraction: Double = 0.42,   // Minimum fraction of the ascent retraced.
    val brakeFraction: Double = 0.55,    // Minimum recovery of downward speed before stopping.
    val stopFraction: Double = 0.15,     // Quiet threshold relative to braking acceleration.
    val preRollSec: Double = 0.16,       // Include motion just before crossing the noise gate.
    val dwellFraction: Double = 0.012,   // Maximum drift during a vision bottom hold.
    val maxBodyDps: Double = 600.0,      // Reject abrupt belt rotation.
    val rtmConfidenceGain: Float = 2.0f, // RTMPose/Mac scores run about half of ML Kit's (field data 2026-12-19); scaled before gating.
    val minPointConfidence: Float = 0.6f, // Minimum usable landmark / vision frame score.
    val shoulderWidthM: Float = 0.4f,    // Approximate scale for vision-only metrics.
    val noseToChinNorm: Float = 0.22f,   // Chin offset in shoulder widths.
    val visionTurnFraction: Double = 0.08, // Reversal hysteresis relative to excursion.
    val bottomHoldSec: Double = 0.12,    // Dwell before accepting a stationary bottom.
    val baselineReps: Int = 3,           // Initial accepted reps per set.
    val singleConfidence: Float = 0.68f, // Confidence ceiling without corroboration.
    val alertConfidence: Float = 0.8f,   // Suppress weaker evidence.
    val shortRatio: Double = 0.68,       // Max travel relative to baseline for short ROM.
    val hangDeficit: Double = 0.23,      // Missing extension as fraction of reference ROM.
    val fastRatio: Double = 0.56,        // Max descent time relative to reference.
    val rotationRatio: Double = 3.0,     // Angular peak multiplier over reference.
    val noiseMargin: Double = 5.0,       // Angular peak floor in resting noise units.
    val lossAtMax: Double = 0.5,         // Fractional velocity loss scored as 100.
    val jitterSec: Double = 0.025,      // Larger receive error re-anchors the entire batch.
    val calDirectionCos: Double = 0.99,  // Whole-window mean direction must agree with the calm quarter (cos).
    val calWholeNoiseG: Double = 0.12,  // Whole-window acceleration variation above this is a movement, not a sway.
    val calWholeGyroDps: Double = 45.0, // Whole-window angular speed above this is a movement, not a sway.
    val calSegGravityTol: Double = 0.05, // A calm quarter's mean |a| must be within this of 1 g (a steady acceleration is not rest).
    val calNoiseCapG: Double = 0.03,    // Reference noise handed to the detector never exceeds this: sway is not sensor noise.
    val calGyroCapDps: Double = 6.0,    // Same for angular speed.
    val visionNeedsImuSec: Double = 20.0, // While IMU data flows, vision-only cycles are ignored until calibrated or this long has passed.
    val remountHoldSec: Double = 0.03,   // A tilt away from the calibrated vertical must persist this long to count as a re-mount (one violent sample is not).
    val minCoverage: Double = 0.6,      // Required fraction of expected calibration samples.
    val maxIntervalPeriods: Double = 15.0, // Limit holes within the calibration window.
    val minCalQuality: Float = 0.15f,    // Retry instead of accepting motion as bias.
    val earlyWindowSec: Double = 1.5,    // Quiet prefix usable if movement interrupts calibration.
    val earlyQuality: Float = 0.8f,     // Require stronger evidence for the shorter window.
    val remountCos: Double = 0.5,       // Recheck a large change from calibrated vertical.
    val remountSec: Double = 0.4,       // Stable window to confirm a new orientation.
    val peakMatchSec: Double = 0.5,     // Peak tolerance for overlapping cross-stream cycles.
    val overlapFraction: Double = 0.5,  // Minimum shared part of the shorter cycle.
    val imageScale: Float? = null,      // Calibrated frontal shoulder width in input coordinates.
    val minImageWidth: Float = 0.10f,   // Narrow projections cannot estimate metric scale.
    val fallbackWidth: Float = 0.16f,   // Approximate image scale for low-confidence tracking.
    val straightElbowDeg: Float = 165f, // Sustained extension at the apex contradicts a pull.
    val elbowWindowSec: Double = 0.2,   // Require reliable samples on both sides of the apex.
    val evidenceGapSec: Double = 0.15,  // Longest separation for adjacent supporting frames.
    val minTiltDeg: Double = 3.0,       // Absolute floor for audible tilt deviations.
    val obviousRotationDps: Double = 15.0, // Log strong rotation before baselines exist.
    val shortElbowDeg: Float = 120f,    // Limited flexion plus missed clearance suggests short ROM.
    val topSpeedMps: Double = 0.025,   // Allow small integrated drift during an IMU top hold.
    val topBand: Double = 0.006,        // Fraction of travel used to time a top plateau.
    val topHoldSec: Double = 0.5,       // Extended plateau makes speed comparison unreliable.
    val speedSpread: Double = 1.45,     // Invalidate a reference contradicted by much faster reps.
    val travelConflict: Double = 0.14,  // Relative displacement disagreement for dynamic motion.
    val lateralG: Double = 0.24,        // Transverse acceleration indicating a poor vertical estimate.
    val flushReturn: Double = 0.96,     // Require near-full return for a bottom without dwell.
) {
    init {
        require(outputHz > 0 && outputHz.isFinite() && clockGain in 0.0..1.0)
        require(1e9 / outputHz >= 1.0 && 1e9 / outputHz < Long.MAX_VALUE.toDouble())
        require(jitterSec >= 0 && minCoverage in 0.0..1.0 && maxIntervalPeriods >= 1)
        require(minCalQuality in 0f..1f && earlyQuality in minCalQuality..1f)
        require(earlyWindowSec > 0 && remountSec > 0 && remountCos in -1.0..1.0)
        require(imageScale == null || (imageScale.isFinite() && imageScale > 0))
        require(minImageWidth > 0 && fallbackWidth > 0 && elbowWindowSec > 0 && evidenceGapSec > 0)
        require(peakMatchSec >= 0 && overlapFraction in 0.0..1.0 && flushReturn in returnFraction..1.0)
        require(topSpeedMps > 0 && topBand in 0.0..1.0 && topHoldSec > 0 && speedSpread > 1 && travelConflict > 0)
        require(baselineReps in 2..3 && gapSec > 0 && fusionSec >= 0 && restSec > 0)
        require(restSpeedMps > 0)
        require(minPhaseSec > 0 && minRepSec > 0 && maxRepSec > minRepSec && preRollSec >= 0)
        require(minTravelM > 0 && maxTravelM > minTravelM && bottomHoldSec >= 0)
        require(minPointConfidence in 0f..1f && singleConfidence in 0f..1f && alertConfidence in 0f..1f)
        require(calibrationSec > 0 && maxNoiseG > 0 && maxRestDps > 0 && gravityToleranceG > 0)
        require(filterSec > 0 && gravitySec > 0 && shoulderWidthM > 0 && lossAtMax > 0)
    }
}
