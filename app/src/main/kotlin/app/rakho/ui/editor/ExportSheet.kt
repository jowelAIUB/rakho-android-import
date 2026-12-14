package app.rakho.ui.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.rakho.R
import app.rakho.domain.export.QualityOption
import app.rakho.domain.export.StorageEstimate
import app.rakho.domain.model.Aspect
import app.rakho.domain.render.OutputProfile
import app.rakho.domain.render.Quality
import app.rakho.ui.PrimaryButton
import app.rakho.ui.formatBytes
import app.rakho.ui.theme.Rakho

/**
 * Screen 13: quality, rescue opt-in, real size estimate and the actual cost (free, no watermark).
 * Only qualities this phone's encoder can make are selectable; the others say why (issue #69).
 * "Smaller file" keeps the resolution and encodes HEVC at half the bitrate, where the phone can
 * make HEVC at the chosen quality; otherwise it is disabled and says why (issue #87).
 *
 * @param options null while the phone's codecs are being checked.
 * @param recommended the quality selected first, or null if the phone can make none of them.
 */
@Composable
internal fun ExportSheet(
    options: List<QualityOption>?,
    recommended: Quality?,
    aspect: Aspect,
    durationFrames: Long,
    rescueDefault: Boolean,
    start: (quality: Quality, smaller: Boolean, rescue: Boolean) -> Unit,
) {
    var quality by rememberSaveable(recommended) { mutableStateOf(recommended) }
    var rescue by rememberSaveable { mutableStateOf(rescueDefault) }
    var smallerAsked by rememberSaveable { mutableStateOf(false) }
    val smallerOk = options?.firstOrNull { it.quality == quality }?.smallerSupported == true
    val smaller = smallerAsked && smallerOk
    Text(stringResource(R.string.export_settings), style = MaterialTheme.typography.titleLarge)
    Text(stringResource(R.string.export_quality))
    if (options == null) {
        Text(stringResource(R.string.export_qualities_checking), color = Rakho.Muted)
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (o in options) {
                FilterChip(quality == o.quality, { quality = o.quality }, enabled = o.supported,
                    label = { Text("${o.quality.shortEdge}p") })
            }
        }
        for (o in options.filterNot { it.supported }) {
            Text(stringResource(R.string.export_quality_unsupported, "${o.quality.shortEdge}p"),
                style = MaterialTheme.typography.bodyMedium, color = Rakho.Muted)
        }
        if (recommended == null) Text(stringResource(R.string.export_no_quality), color = Rakho.Warning)
    }
    quality?.let { chosen ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.export_smaller))
                Text(
                    if (smallerOk) stringResource(R.string.export_smaller_body)
                    else stringResource(R.string.export_smaller_unsupported, "${chosen.shortEdge}p"),
                    style = MaterialTheme.typography.bodyMedium, color = Rakho.Muted,
                )
            }
            Switch(smaller, { smallerAsked = it }, enabled = smallerOk, modifier = Modifier.testTag("export_smaller"))
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.export_rescue))
            Text(stringResource(R.string.export_rescue_body), style = MaterialTheme.typography.bodyMedium, color = Rakho.Muted)
        }
        Switch(rescue, { rescue = it })
    }
    quality?.let { q ->
        val estimate = StorageEstimate.of(OutputProfile.of(q, aspect, smaller = smaller), durationFrames)
        Text(stringResource(R.string.export_estimate, formatBytes(estimate.outputBytes), formatBytes(estimate.peakBytes)), color = Rakho.Muted)
    }
    Text(stringResource(R.string.export_cost), color = Rakho.Action)
    PrimaryButton(stringResource(R.string.export_start), { quality?.let { start(it, smaller, rescue) } }, enabled = quality != null)
}
