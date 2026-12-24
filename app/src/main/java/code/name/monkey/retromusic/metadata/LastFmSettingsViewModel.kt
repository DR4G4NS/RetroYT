package code.name.monkey.retromusic.metadata

import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LastFmSettingsViewModel(private val keys: LastFmKeyAccess) : ViewModel() {
    enum class Status { LOADING, DISABLED, CONFIGURED, FAILED }
    val status = MutableLiveData(Status.LOADING)
    private var jobActive = false
    init { update { } }
    fun save(key: String) = update { keys.save(key) }
    fun clear() = update { keys.clear() }
    private fun update(action: () -> Unit) {
        if (status.value == Status.LOADING && jobActive) return
        jobActive = true
        status.value = Status.LOADING
        viewModelScope.launch {
            val next = try {
                withContext(Dispatchers.IO) {
                    action()
                    if (keys.read() != null) Status.CONFIGURED else Status.DISABLED
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { Status.FAILED }
            finally { jobActive = false }
            status.value = next
        }
    }
}
