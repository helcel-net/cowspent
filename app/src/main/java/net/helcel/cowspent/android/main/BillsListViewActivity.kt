package net.helcel.cowspent.android.main

import android.app.SearchManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.IntentFilter
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.util.Base64
import android.util.Log
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.view.ActionMode
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Sync
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import com.nextcloud.android.sso.helper.SingleAccountHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.helcel.cowspent.R
import net.helcel.cowspent.android.account.AccountActivity
import net.helcel.cowspent.android.bill_edit.EditBillActivity
import net.helcel.cowspent.android.bill_label.LabelBillsActivity
import net.helcel.cowspent.android.currencies.ManageCurrenciesActivity
import net.helcel.cowspent.android.helper.showToast
import net.helcel.cowspent.android.project.create.NewProjectActivity
import net.helcel.cowspent.android.project.edit.EditProjectActivity
import net.helcel.cowspent.android.settings.PreferencesActivity
import net.helcel.cowspent.model.Category
import net.helcel.cowspent.model.DBBill
import net.helcel.cowspent.model.DBProject
import net.helcel.cowspent.model.GroupedBill
import net.helcel.cowspent.model.ProjectType
import net.helcel.cowspent.persistence.CowspentSQLiteOpenHelper
import net.helcel.cowspent.persistence.CowspentServerSyncHelper
import net.helcel.cowspent.theme.ThemeUtils
import net.helcel.cowspent.util.BillFormatter
import net.helcel.cowspent.util.CategoryUtils
import net.helcel.cowspent.util.CospendClientUtil
import net.helcel.cowspent.util.ExportUtil
import net.helcel.cowspent.util.ICallback
import net.helcel.cowspent.util.IRefreshBillsListCallback
import net.helcel.cowspent.util.LocalNetworkPermissionHelper
import net.helcel.cowspent.util.SyncSettings
import net.helcel.cowspent.util.SupportUtil
import net.helcel.cowspent.util.VersatileProjectSyncClient
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

class BillsListViewActivity :
    AppCompatActivity(),
    IRefreshBillsListCallback {

    internal val viewModel: BillsListViewModel by viewModels()

    companion object {
        var DEBUG = false

        private val TAG = BillsListViewActivity::class.java.simpleName

        // Opening a project only re-syncs it if it has not synced within this window.
        private const val SELECTED_PROJECT_SYNC_INTERVAL_MS = 60 * 1000L

        private const val SAVED_STATE_NAVIGATION_SELECTION = "navigationSelection"
        private const val SAVED_STATE_NAVIGATION_OPEN = "navigationOpen"

        private var contentToExport = ""
        var isActivityVisible = false
            private set
    }

    private var navigationSelection = Category(null, null)
    private var navigationOpen: String? = ""

    private var mActionMode: ActionMode? = null
    private lateinit var db: CowspentSQLiteOpenHelper
    private val localNetworkPermissionHelper = LocalNetworkPermissionHelper(this)
    
    private val syncCallBack = object : ICallback {
        override fun onFinish() {
            mActionMode?.finish()
            viewModel.isRefreshing = false
            refreshLists()
        }

        override fun onFinish(result: String, message: String) {}

        override fun onScheduled() {
            // Being queued is not being done. Clearing the indicator here stops the spinner while a
            // large project is still downloading; synchronize() already releases it when nothing
            // actually started.
        }
    }

    private val addProjectLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) {
            var pid = data.getLongExtra(MainConstants.CREATED_PROJECT, 0)
            var created = true
            if (pid == 0L) {
                created = false
                pid = data.getLongExtra(MainConstants.ADDED_PROJECT, 0)
            }
            if (DEBUG) Log.d(TAG, "BILLS request code : addproject $pid")
            if (pid != 0L) {
                viewModel.selectedMemberId = null
                setSelectedProject(pid)
                Log.d(TAG, "CREATED project id: $pid")
                lifecycleScope.launch {
                    val addedProj = withContext(Dispatchers.IO) { db.getProject(pid) }
                    val message = getString(R.string.msg_project_added, addedProj?.name?.ifEmpty { addedProj.remoteId } ?: pid.toString())
                    showToast(this@BillsListViewActivity, message)
                }
            }
        }
        setupDrawerProjects()
    }

    private val serverSettingsLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            updateUsernameInDrawer()
            db = CowspentSQLiteOpenHelper.getInstance(this)
            if (CowspentServerSyncHelper.isNextcloudAccountConfigured(applicationContext)) {
                db.cowspentServerSyncHelper.runAccountProjectsSync()
            }
            if (!db.cowspentServerSyncHelper.isSyncPossible) {
                if (CowspentServerSyncHelper.isNextcloudAccountConfigured(applicationContext)) {
                    showToast(this@BillsListViewActivity, getString(R.string.error_sync, getString(CospendClientUtil.LoginStatus.NO_NETWORK.str)), Toast.LENGTH_LONG)
                }
            }
        }
    }

    private val createBillLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
    }

    private val editBillLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) {
            val billId = data.getLongExtra(MainConstants.BILL_TO_DUPLICATE, 0)
            if (billId != 0L) {
                duplicateBill(billId)
            }
        }
    }

    private val editProjectLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) {
            var pid = data.getLongExtra(MainConstants.DELETED_PROJECT, 0)
            if (pid != 0L) {
                setSelectedProject(0)
            }
            pid = data.getLongExtra(MainConstants.EDITED_PROJECT, 0)
            if (pid != 0L) {
                viewModel.selectedMemberId = null
                setSelectedProject(pid)
            }
        }
        setupDrawerProjects()
    }

    private val labelBillsLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        refreshLists()
    }

    private val saveFileLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) {
            val fileUri = data.data
            fileUri?.let { saveToFileUri(contentToExport, it) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        isActivityVisible = true
        if (savedInstanceState != null) {
            navigationSelection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                savedInstanceState.getSerializable(SAVED_STATE_NAVIGATION_SELECTION, Category::class.java)!!
            } else {
                @Suppress("DEPRECATION")
                savedInstanceState.getSerializable(SAVED_STATE_NAVIGATION_SELECTION) as Category
            }
            navigationOpen = savedInstanceState.getString(SAVED_STATE_NAVIGATION_OPEN)
        }

        db = CowspentSQLiteOpenHelper.getInstance(this)

        setupDrawerProjects()

        updateUsernameInDrawer()

        setContent {
            ThemeUtils.CowspentTheme {
                BillsListScreen(
                    viewModel = viewModel,
                    db = db,
                    refreshCallback = this,
                    onAddBillClick = {
                        val selectedProjectId = PreferenceManager.getDefaultSharedPreferences(applicationContext).getLong("selected_project", 0)
                        if (selectedProjectId != 0L) {
                            lifecycleScope.launch {
                                val members = withContext(Dispatchers.IO) { db.getActivatedMembersOfProject(selectedProjectId) }
                                if (members.isEmpty()) {
                                    showToast(this@BillsListViewActivity, getString(R.string.error_no_members))
                                } else {
                                    val proj = withContext(Dispatchers.IO) { db.getProject(selectedProjectId) }
                                    val createIntent = Intent(applicationContext, EditBillActivity::class.java).apply {
                                        putExtra(EditBillActivity.PARAM_PROJECT_ID, selectedProjectId)
                                        putExtra(EditBillActivity.PARAM_PROJECT_TYPE, proj?.type?.id)
                                    }
                                    createBillLauncher.launch(createIntent)
                                }
                            }
                        }
                    },
                    onBillClick = { bill: DBBill ->
                        lifecycleScope.launch {
                            val pid = PreferenceManager.getDefaultSharedPreferences(applicationContext).getLong("selected_project", 0)
                            val proj = withContext(Dispatchers.IO) { db.getProject(pid) }
                            val intent = Intent(applicationContext, EditBillActivity::class.java).apply {
                                if (bill is GroupedBill) {
                                    val ids = bill.sourceBills.map { it.id }.toLongArray()
                                    putExtra(EditBillActivity.PARAM_GROUPED_BILL_IDS, ids)
                                } else {
                                    putExtra(EditBillActivity.PARAM_BILL_ID, bill.id)
                                }
                                putExtra(EditBillActivity.PARAM_PROJECT_TYPE, proj?.type?.id)
                                putExtra(EditBillActivity.PARAM_PROJECT_ID, pid)
                            }
                            editBillLauncher.launch(intent)
                        }
                    },
                    onProjectClick = { pid: Long -> onProjectClick(pid) },
                    onProjectOptionsClick = { pid: Long -> onManageProjectClick(pid) },
                    onProjectAction = { pid, actionIndex ->
                        when (actionIndex) {
                            0 -> onEditProjectClick(pid)
                            1 -> {
                                val proj = db.getProject(pid)
                                if (proj?.type == ProjectType.COSPEND) {
                                    onArchiveProjectClick(pid)
                                } else {
                                    onRemoveProjectClick(pid)
                                }
                            }
                            2 -> onManageMembersClick(pid)
                            3 -> onManageCurrenciesClick(pid)
                            4 -> onProjectStatisticsClick(pid)
                            5 -> onSettleProjectClick(pid)
                            6 -> onShareProjectClick(pid)
                            7 -> onExportProjectClick(pid)
                            8 -> {
                                startActivity(net.helcel.cowspent.android.label.LabelManagementActivity.createIntent(this@BillsListViewActivity, pid))
                            }
                            9 -> onRemoveProjectClick(pid)
                        }
                    },
                    onAccountSwitcherClick = {
                        serverSettingsLauncher.launch(Intent(this, AccountActivity::class.java))
                    },
                    onAddProjectClick = { addProject() },
                    onAppSettingsClick = {
                        serverSettingsLauncher.launch(Intent(this, PreferencesActivity::class.java))
                    },
                    onLabelBillsClick = {
                        val selectedProjectId = PreferenceManager.getDefaultSharedPreferences(applicationContext).getLong("selected_project", 0)
                        if (selectedProjectId != 0L) {
                            labelBillsLauncher.launch(LabelBillsActivity.createIntent(this, selectedProjectId))
                        }
                    },
                    onRefresh = { synchronize(SyncTrigger.MANUAL) }
                )
            }
        }

        lifecycleScope.launch {
            val empty = withContext(Dispatchers.IO) { db.projects.isEmpty() }
            if (empty && !CowspentServerSyncHelper.isNextcloudAccountConfigured(this@BillsListViewActivity)) {
                viewModel.showNoProjects = true
            }

            val preferences = PreferenceManager.getDefaultSharedPreferences(applicationContext)
            val selectedProjectId = preferences.getLong("selected_project", 0)
            if (selectedProjectId == 0L) {
                val dbProjects = withContext(Dispatchers.IO) { db.projects }
                if (dbProjects.isNotEmpty()) {
                    setSelectedProject(dbProjects[0].id)
                }
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                finish()
            }
        })

        val projectToSelect = intent.getLongExtra(MainConstants.PARAM_PROJECT_TO_SELECT, 0)
        if (projectToSelect != 0L) {
            setSelectedProject(projectToSelect)
            lifecycleScope.launch {
                val project = withContext(Dispatchers.IO) { db.getProject(projectToSelect) }
                val dialogContent = intent.getStringExtra(MainConstants.PARAM_DIALOG_CONTENT)
                if (dialogContent != null && project != null) {
                    viewModel.showDialog(
                        title = getString(R.string.activity_dialog_title, project.name),
                        message = dialogContent,
                        positiveText = getString(android.R.string.ok),
                        icon = Icons.Default.Sync
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val preferences = PreferenceManager.getDefaultSharedPreferences(applicationContext)
        val selectedProjectId = preferences.getLong("selected_project", 0)
        setupDrawerProjects()
        if (selectedProjectId != 0L) {
            refreshLists()
        }
        viewModel.isRefreshing = false

        registerBroadcastReceiver()
        isActivityVisible = true

        synchronize(SyncTrigger.APP_OPEN)
    }

    private fun configuredServerUrls(projects: List<DBProject>): List<String> = buildList {
        addAll(projects.filterNot { it.isLocal }.mapNotNull { it.serverUrl })
        if (CowspentServerSyncHelper.isNextcloudAccountConfigured(applicationContext)) {
            val preferences = PreferenceManager.getDefaultSharedPreferences(applicationContext)
            val accountUrl = if (preferences.getBoolean(AccountActivity.SETTINGS_USE_SSO, false)) {
                preferences.getString(AccountActivity.SETTINGS_SSO_URL, null)
            } else {
                preferences.getString(AccountActivity.SETTINGS_URL, null)
            }
            accountUrl?.let(::add)
        }
    }

    override fun onPause() {
        super.onPause()
        try {
            unregisterReceiver(mBroadcastReceiver)
        } catch (_: RuntimeException) {
            if (DEBUG) Log.d(TAG, "RECEIVER PROBLEM, let's ignore it...")
        }
        // The helper outlives the activity, and it only drains its pull callbacks when a task
        // starts; drop ours so a paused activity is not retained by it.
        db.cowspentServerSyncHelper.removeCallbackPull(syncCallBack)
        isActivityVisible = false
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putSerializable(SAVED_STATE_NAVIGATION_SELECTION, navigationSelection)
        outState.putString(SAVED_STATE_NAVIGATION_OPEN, navigationOpen)
    }

    private fun setupDrawerProjects() {
        val selectedProjectId = PreferenceManager.getDefaultSharedPreferences(applicationContext).getLong("selected_project", 0)
        lifecycleScope.launch {
            val projects = withContext(Dispatchers.IO) { db.projects }
            viewModel.projects = projects
            setSelectedProject(selectedProjectId)
        }
    }

    fun onProjectClick(projectId: Long) {
        if (viewModel.selectedProjectId != projectId) {
            viewModel.selectedMemberId = null
            viewModel.bills = emptyList()
            viewModel.isLoadingBills = true
        }
        setSelectedProject(projectId)
        navigationSelection = Category(null, null)
        refreshLists(true)

        synchronize(SyncTrigger.PROJECT_OPEN)
    }

    fun onManageProjectClick(projectId: Long) {
        viewModel.showProjectOptionsDialogByProjectId = projectId
    }

    private fun onEditProjectClick(projectId: Long) {
        if (projectId == 0L) return
        val intent = Intent(applicationContext, EditProjectActivity::class.java).apply {
            putExtra(EditProjectActivity.PARAM_PROJECT_ID, projectId)
        }
        editProjectLauncher.launch(intent)
    }

    private fun onRemoveProjectClick(projectId: Long) {
        if (projectId == 0L) return
        lifecycleScope.launch {
            val (proj, unsyncedBills) = withContext(Dispatchers.IO) {
                val p = db.getProject(projectId) ?: return@withContext null
                p to db.countUnsyncedBills(projectId)
            } ?: return@launch

            val message = buildString {
                if (!proj.isLocal) append(getString(R.string.dialog_confirm_remove_project_msg))
                if (unsyncedBills > 0) {
                    if (isNotEmpty()) append("\n\n")
                    append(
                        resources.getQuantityString(
                            R.plurals.warning_unsynced_bills, unsyncedBills, unsyncedBills
                        )
                    )
                }
            }

            viewModel.showDialog(
                title = getString(R.string.title_confirm),
                message = message.ifEmpty { null },
                positiveText = getString(R.string.simple_yes),
                onConfirm = {
                    lifecycleScope.launch {
                        withContext(Dispatchers.IO) {
                            db.deleteProject(projectId)
                            // Otherwise the next account sync sees a project the account offers
                            // with no local row, and creates it again.
                            CowspentServerSyncHelper.forgetAccountProject(applicationContext, proj)
                            PreferenceManager.getDefaultSharedPreferences(applicationContext)
                                .edit { remove(lastProjectSyncKey(projectId)) }
                            val dbProjects = db.projects
                            if (dbProjects.isNotEmpty()) setSelectedProject(dbProjects[0].id) else setSelectedProject(0)
                        }
                        setupDrawerProjects()
                        refreshLists()
                        synchronize(SyncTrigger.PROJECT_OPEN)
                        val projectNameString = proj.name.ifEmpty { proj.remoteId }
                        showToast(this@BillsListViewActivity, getString(R.string.remove_project_confirmation, projectNameString))
                    }
                },
                negativeText = getString(R.string.simple_no)
            )
        }
    }

    private fun onArchiveProjectClick(projectId: Long) {
        if (projectId == 0L) return
        lifecycleScope.launch {
            val proj = withContext(Dispatchers.IO) { db.getProject(projectId) } ?: return@launch
            val isArchiving = !proj.isArchived

            val localArchivedTs = if (isArchiving) System.currentTimeMillis() / 1000 else 0L
            val remoteArchivedTs = if (isArchiving) {
               localArchivedTs
            } else {
                VersatileProjectSyncClient.REMOTE_ARCHIVED_TS_UNSET
            }

            withContext(Dispatchers.IO) {
                db.updateProject(
                    projId = projectId,
                    newArchivedTs = localArchivedTs
                )
            }
            
            if (!proj.isLocal) {
                db.cowspentServerSyncHelper.editRemoteProject(
                    projId = projectId,
                    newArchivedTs = remoteArchivedTs,
                    callback = object : ICallback {
                        override fun onFinish() {}
                        override fun onFinish(result: String, message: String) {
                            if (message.isNotEmpty()) {
                                showToast(this@BillsListViewActivity, getString(R.string.error_sync, message))
                            }
                        }
                        override fun onScheduled() {}
                    }
                )
            }
            
            setupDrawerProjects()
            refreshLists()
            
            val msgRes = if (isArchiving) R.string.action_archive else R.string.action_unarchive
            showToast(this@BillsListViewActivity, getString(msgRes))
        }
    }

    fun onManageMembersClick(projectId: Long) {
        if (projectId == 0L) return
        lifecycleScope.launch {
            val project = withContext(Dispatchers.IO) { db.getProject(projectId) } ?: return@launch
            if (project.myAccessLevel != DBProject.ACCESS_LEVEL_UNKNOWN && project.myAccessLevel < DBProject.ACCESS_LEVEL_MAINTAINER) {
                showToast(this@BillsListViewActivity, getString(R.string.insufficient_access_level))
                return@launch
            }

            startActivity(net.helcel.cowspent.android.project.member.MemberManagementActivity.createIntent(this@BillsListViewActivity, projectId))
        }
    }

    fun onManageCurrenciesClick(projectId: Long) {
        lifecycleScope.launch {
            val proj = withContext(Dispatchers.IO) { db.getProject(projectId) }
            if (proj != null) {
                startActivity(Intent(applicationContext, ManageCurrenciesActivity::class.java).apply {
                    putExtra(ManageCurrenciesActivity.EXTRA_PROJECT_ID, projectId)
                })
            }
        }
    }

    fun onProjectStatisticsClick(projectId: Long) {
        viewModel.showStatisticsDialogByProjectId = projectId
    }

    fun onSettleProjectClick(projectId: Long) {
        viewModel.showSettlementDialogByProjectId = projectId
    }

    fun onShareProjectClick(projectId: Long) {
        lifecycleScope.launch {
            val proj = withContext(Dispatchers.IO) { db.getProject(projectId) }
            if (projectId != 0L && proj?.isShareable() == true) viewModel.showShareDialogByProjectId = projectId
            else showToast(this@BillsListViewActivity, getString(R.string.error_share_impossible), Toast.LENGTH_LONG)
        }
    }

    fun onExportProjectClick(projectId: Long) {
        if (projectId == 0L) return
        lifecycleScope.launch {
            contentToExport = withContext(Dispatchers.IO) { ExportUtil.createExportContent(db, projectId) }
            val fileName = withContext(Dispatchers.IO) { ExportUtil.createExportFileName(db, projectId) }
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "text/csv"
                putExtra(Intent.EXTRA_TITLE, fileName)
            }
            saveFileLauncher.launch(intent)
        }
    }

    private fun saveToFileUri(content: String, fileUri: Uri) {
        try {
            contentResolver.openOutputStream(fileUri)?.use { outputStream ->
                outputStream.writer().use { it.write(content) }
            }
            showToast(this,getString(R.string.file_saved_success, fileUri.lastPathSegment?.replace(Environment.getExternalStorageDirectory().toString(), "")))
        } catch (e: IOException) {
            Log.e("Exception", "File write failed: $e")
            showToast(this,e.toString())
        }
    }

    private fun addProject() {
        lifecycleScope.launch {
            var defaultNcUrl = if (CowspentServerSyncHelper.isNextcloudAccountConfigured(this@BillsListViewActivity)) {
                CowspentServerSyncHelper.getNextcloudAccountServerUrl(this@BillsListViewActivity)
            } else "https://mynextcloud.org"

            val dbProjects = withContext(Dispatchers.IO) { db.projects }
            for (project in dbProjects) {
                val url = project.serverUrl
                if (!url.isNullOrEmpty() && url.contains("/index.php/apps/cospend")) {
                    defaultNcUrl = url.replace("/index.php/apps/cospend", "")
                    break
                }
            }
            val intent = Intent(applicationContext, NewProjectActivity::class.java).apply {
                putExtra(NewProjectActivity.PARAM_DEFAULT_NC_URL, defaultNcUrl)
            }
            addProjectLauncher.launch(intent)
        }
    }

    private fun setSelectedProject(projectId: Long) {
        val preferences = PreferenceManager.getDefaultSharedPreferences(applicationContext)
        preferences.edit { putLong("selected_project", projectId) }

        lifecycleScope.launch {
            val (proj, members, memberBalances) = withContext(Dispatchers.IO) {
                var proj = db.getProject(projectId)
                if (proj == null) {
                    val dbProjects = db.projects
                    if (dbProjects.isNotEmpty()) {
                        proj = dbProjects[0]
                        preferences.edit { putLong("selected_project", proj.id) }
                    } else {
                        return@withContext Triple(null, emptyList(), emptyMap<Long, Double>())
                    }
                }

                val members = db.getMembersOfProject(proj.id, null)
                val bills = db.getBillsOfProject(proj.id)
                val categories = db.getCategories(proj.id)
                val reimbursementCategoryId = CategoryUtils.getReimbursementCategoryId(categories, proj.id, proj.remoteId)
                val balances = HashMap<Long, Double>()
                SupportUtil.getStats(
                    members, bills,
                    mutableMapOf(), balances, mutableMapOf(), mutableMapOf(),
                    -1000L, -1000L, reimbursementCategoryId, null, null
                )
                Triple(proj, members, balances)
            }

            if (proj == null) {
                viewModel.selectedProjectId = 0L
                return@launch
            }

            if (viewModel.selectedProjectId != proj.id) {
                viewModel.selectedMemberId = null
            }
            viewModel.selectedProjectId = proj.id
            viewModel.members = members
            viewModel.memberBalances = memberBalances

            updateLastSyncText(proj)
        }
    }

    private fun updateLastSyncText(proj: DBProject?) {
        if (proj == null || proj.isLocal) {
            viewModel.lastSyncText = ""
        } else {
            val lastSyncTimestamp = proj.lastSyncedTimestamp ?: 0
            val cal = Calendar.getInstance().apply { timeInMillis = lastSyncTimestamp * 1000 }
            val text = getString(R.string.drawer_last_sync, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE))
            viewModel.lastSyncText = text
        }
    }

    fun refreshLists() = refreshLists(false)

    override fun refreshLists(scrollToTop: Boolean) {
        val selectedProjectId = PreferenceManager.getDefaultSharedPreferences(applicationContext).getLong("selected_project", 0)
        
        lifecycleScope.launch {
            try {
                val (projId, projName) = withContext(Dispatchers.IO) {
                    if (selectedProjectId != 0L) {
                        db.getProject(selectedProjectId)?.let {
                            it.id to (if (it.name == "null" || it.name.isEmpty()) it.remoteId else it.name)
                        } ?: (0L to "")
                    } else {
                        0L to ""
                    }
                }
            
                val title = if (selectedProjectId != 0L) projName else getString(R.string.app_name)
            
                setSelectedProject(selectedProjectId)
                viewModel.title = title
                val query = viewModel.searchQuery.ifEmpty { null }

                val (ljItems, memberCount) = withContext(Dispatchers.IO) {
                    val db = CowspentSQLiteOpenHelper.getInstance(applicationContext)
                    val billList: List<DBBill> = if (projId != 0L) {
                        db.searchBills(query, projId)
                    } else {
                        ArrayList()
                    }

                    val bills = billList.filter {
                        val mid = viewModel.selectedMemberId
                        mid == null || mid == it.payerId || it.billOwersIds.contains(mid)
                    }

                    viewModel.hasUnlabeledBills = bills.any { it.categoryId == 0L && it.state != DBBill.STATE_DELETED }

                    val projectMembers = db.getMembersOfProject(projId, null)
                    val memberMap = projectMembers.associateBy { it.id }

                    val projectPaymentModes = db.getPaymentModes(projId).associateBy { it.id }
                    val projectCategories = db.getCategories(projId).associateBy { it.id }

                    BillFormatter.formatBills(
                        bills,
                        memberMap,
                        projectCategories,
                        projectPaymentModes
                    )

                    val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
                    val itemList = BillsListUtils.groupAndSectionBills(
                        bills,
                        memberMap,
                        sdf,
                        applicationContext
                    )

                    itemList to projectMembers.size
                }

                viewModel.showNoProjects = false
                viewModel.showNoMembers = false
                viewModel.showNoBills = false

                when {
                    memberCount == 0 -> {
                        viewModel.showNoMembers = true
                    }
                    ljItems.isEmpty() -> {
                        viewModel.showNoBills = true
                        viewModel.bills = emptyList()
                    }
                    else -> {
                        viewModel.bills = ljItems
                    }
                }
            } finally {
                viewModel.isLoadingBills = false
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        if (Intent.ACTION_SEARCH == intent.action) {
            viewModel.searchQuery = intent.getStringExtra(SearchManager.QUERY) ?: ""
        }
        super.onNewIntent(intent)
    }

    private fun duplicateBill(billId: Long) {
        val selectedProjectId = PreferenceManager.getDefaultSharedPreferences(applicationContext).getLong("selected_project", 0)
        if (selectedProjectId != 0L) {
            lifecycleScope.launch {
                val members = withContext(Dispatchers.IO) { db.getActivatedMembersOfProject(selectedProjectId) }
                if (members.isEmpty()) {
                    showToast(this@BillsListViewActivity, getString(R.string.error_no_member))
                } else {
                    val projType = withContext(Dispatchers.IO) { db.getProject(selectedProjectId)?.type?.id }
                    val intent = Intent(applicationContext, EditBillActivity::class.java).apply {
                        putExtra(EditBillActivity.PARAM_PROJECT_ID, selectedProjectId)
                        putExtra(EditBillActivity.PARAM_PROJECT_TYPE, projType)
                        putExtra(EditBillActivity.PARAM_BILL_ID_TO_DUPLICATE, billId)
                    }
                    createBillLauncher.launch(intent)
                }
            }
        }
    }

    private fun updateUsernameInDrawer() {
        if (!CowspentServerSyncHelper.isNextcloudAccountConfigured(this)) {
            val text = getString(R.string.drawer_no_account)
            viewModel.accountName = text
            updateAvatarInDrawer(false)
        } else {
            val preferences = PreferenceManager.getDefaultSharedPreferences(this)
            val (user, server) = if (preferences.getBoolean(AccountActivity.SETTINGS_USE_SSO, false)) {
                try {
                    val ssoAccount = SingleAccountHelper.getCurrentSingleSignOnAccount(this)
                    ssoAccount.userId to ssoAccount.url.replace(Regex("/+$"), "").replace(Regex("^https?://"), "")
                } catch (_: Exception) { "error" to "error" }
            } else {
                preferences.getString(AccountActivity.SETTINGS_USERNAME, "") to preferences.getString(
                    AccountActivity.SETTINGS_URL, "")?.replace(Regex("/+$"), "")?.replace(Regex("^https?://"), "")
            }
            val text = "$user@$server"
            viewModel.accountName = text
            updateAvatarInDrawer(true)
        }
    }

    private fun updateAvatarInDrawer(isConfigured: Boolean) {
        if (isConfigured) {
            val avatarB64 = PreferenceManager.getDefaultSharedPreferences(this).getString(getString(R.string.pref_key_avatar), "")
            if (!avatarB64.isNullOrEmpty()) {
                try {
                    val bytes = Base64.decode(avatarB64, Base64.DEFAULT)
                    viewModel.userAvatar = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                } catch (_: Exception) {
                    viewModel.userAvatar = null
                }
            } else {
                viewModel.userAvatar = null
            }
        } else {
            viewModel.userAvatar = null
        }
    }

    /**
     * What prompted a sync. Only [APP_OPEN] may refresh the account and every project, and only
     * then when the SyncOnOpen interval has elapsed; the other triggers touch the selected
     * project alone.
     */
    @VisibleForTesting
    internal enum class SyncTrigger { APP_OPEN, PROJECT_OPEN, MANUAL }

    @VisibleForTesting
    internal fun synchronize(trigger: SyncTrigger) {
        lifecycleScope.launch {
            val projects = withContext(Dispatchers.IO) { db.projects }
            localNetworkPermissionHelper.runWithAccess(
                configuredServerUrls(projects),
                action = {
                    synchronizeAfterPermission(trigger)
                    if (trigger == SyncTrigger.APP_OPEN) {
                        lifecycleScope.launch {
                            syncNewlyDiscoveredProjects(withContext(Dispatchers.IO) { db.projects })
                        }
                        updateAvatarInDrawer(
                            CowspentServerSyncHelper.isNextcloudAccountConfigured(this@BillsListViewActivity)
                        )
                    }
                }
            )
        }
    }

    private fun synchronizeAfterPermission(trigger: SyncTrigger) {
        val preferences = PreferenceManager.getDefaultSharedPreferences(applicationContext)
        // isSyncPossible is networkConnected && !offlineMode, so offline mode is already covered
        // here - including for a manual refresh, which cannot currently override it.
        if (!db.cowspentServerSyncHelper.isSyncPossible) return

        val selectedProjectId = preferences.getLong("selected_project", 0)
        val now = System.currentTimeMillis()

        // The account tells the app which projects exist at all, so a project joined elsewhere only
        // shows up once it has been read. That happens on login, on opening the app - throttled by
        // the interval so resuming does not repeat it - and on a manual refresh, which is an
        // explicit ask and so is never throttled.
        val intervalMinutes = SyncSettings.OPEN_SYNC_INTERVAL_MINUTES
        val lastAccountSync = preferences.getLong(getString(R.string.pref_key_last_account_sync_timestamp), 0L)
        val openPass = trigger == SyncTrigger.APP_OPEN &&
            now - lastAccountSync > intervalMinutes * 60 * 1000L
        val accountSyncDue = openPass || trigger == SyncTrigger.MANUAL

        lifecycleScope.launch {
            val remoteProjects = withContext(Dispatchers.IO) { db.projects }
                .filter { !it.isLocal }
                // Only the first one scheduled actually starts - the rest queue behind it - and it
                // takes the screen's callback with it. So the selected project goes first: otherwise
                // the spinner follows a project the user is not looking at, stops when that one
                // finishes, and theirs is reported as empty while it is still waiting its turn.
                .sortedByDescending { it.id == selectedProjectId }

            viewModel.isRefreshing = true
            db.cowspentServerSyncHelper.addCallbackPull(syncCallBack)

            if (accountSyncDue && CowspentServerSyncHelper.isNextcloudAccountConfigured(applicationContext)) {
                db.cowspentServerSyncHelper.runAccountProjectsSync()
            }

            val started = if (openPass) {
                // The pass is throttled by this stamp, so it has to be written here rather than
                // left to the account sync: that only runs when an account is configured and only
                // records itself on success, so without one the stamp stayed at zero and the pass
                // repeated on every single resume, re-scheduling every project each time.
                preferences.edit {
                    putLong(getString(R.string.pref_key_last_account_sync_timestamp), now)
                }
                remoteProjects.filter { !it.isArchived }.count {
                    val full = neverSynced(it)
                    val scheduled = db.cowspentServerSyncHelper.scheduleSync(false, it, full) != null
                    if (scheduled) {
                        markProjectSynced(preferences, it.id, now)
                        if (full) markFullySynced(preferences, it.id, now)
                    }
                    scheduled
                }
            } else {
                val selectedProj = remoteProjects.find { it.id == selectedProjectId }
                val lastSync = preferences.getLong(lastProjectSyncKey(selectedProjectId), 0L)
                // The pull writes the project cursor only after it has applied everything, so a cursor
                // still at zero means no sync ever finished and nothing is stored locally.
                // Throttling that strands the user on an empty list with no spinner - which is what
                // the back gesture does to a large project, since it destroys the activity while
                // the sync is still running. IHateMoney never advances the cursor, so the interval
                // stays in charge there.
                val neverCompleted = selectedProj != null && neverSynced(selectedProj)
                val due = trigger == SyncTrigger.MANUAL || neverCompleted ||
                    now - lastSync > SELECTED_PROJECT_SYNC_INTERVAL_MS
                val fullSync = neverCompleted || (trigger == SyncTrigger.MANUAL &&
                    !partialRefreshPreferred(preferences, selectedProjectId, now))
                if (selectedProj != null && due &&
                    db.cowspentServerSyncHelper.scheduleSync(false, selectedProj, fullSync) != null
                ) {
                    markProjectSynced(preferences, selectedProj.id, now)
                    if (fullSync) markFullySynced(preferences, selectedProj.id, now)
                    1
                } else 0
            }

            // Only a task that actually started reports back through syncCallBack, so clear
            // the indicator here when none did - nothing else would.
            if (started == 0) viewModel.isRefreshing = false
        }
    }

    private fun neverSynced(project: DBProject) =
        project.type != ProjectType.IHATEMONEY && (project.lastSyncedTimestamp ?: 0L) == 0L

    @VisibleForTesting
    internal fun syncNewlyDiscoveredProjects(projects: List<DBProject>) {
        if (!db.cowspentServerSyncHelper.isSyncPossible) return
        val preferences = PreferenceManager.getDefaultSharedPreferences(applicationContext)
        val now = System.currentTimeMillis()
        projects
            .filter { !it.isLocal && !it.isArchived && neverSynced(it) }
            .forEach {
                if (db.cowspentServerSyncHelper.scheduleSync(false, it, true) != null) {
                    markProjectSynced(preferences, it.id, now)
                    markFullySynced(preferences, it.id, now)
                }
            }
    }

    private fun lastProjectSyncKey(projectId: Long) = "lastProjectSyncTimestamp_$projectId"
    private fun lastFullSyncKey(projectId: Long) = "lastFullSyncTimestamp_$projectId"

    private fun markFullySynced(preferences: SharedPreferences, projectId: Long, at: Long) {
        preferences.edit { putLong(lastFullSyncKey(projectId), at) }
    }

    /**
     * Whether a pull to refresh should settle for the cheaper paged walk.
     *
     * A refresh by hand normally re-downloads the whole project, which is what makes it a usable
     * repair when the local copy looks wrong. On a large project that is expensive to repeat, so
     * with beta features on a refresh that follows a recent full one walks the recent pages
     * instead - the common case of pulling twice in a row costs a page rather than the project.
     */
    private fun partialRefreshPreferred(
        preferences: SharedPreferences,
        projectId: Long,
        now: Long
    ): Boolean {
        if (!preferences.getBoolean(getString(R.string.pref_key_extra_features), false)) return false
        // "Always" means what it says: every manual refresh is a full sync.
        val delayMinutes = SyncSettings.fullSyncDelayMinutes(applicationContext)
        if (delayMinutes == 0) return false
        val lastFull = preferences.getLong(lastFullSyncKey(projectId), 0L)
        if (lastFull == 0L) return false
        return now - lastFull < delayMinutes * 60 * 1000L
    }
    private fun markProjectSynced(preferences: SharedPreferences, projectId: Long, at: Long) {
        preferences.edit { putLong(lastProjectSyncKey(projectId), at) }
    }

    private fun registerBroadcastReceiver() {
        val filter = IntentFilter().apply {
            addAction(MainConstants.BROADCAST_PROJECT_SYNC_FAILED)
            addAction(MainConstants.BROADCAST_PROJECT_SYNCED)
            addAction(MainConstants.BROADCAST_SYNC_PROJECT)
            addAction(MainConstants.BROADCAST_NETWORK_AVAILABLE)
            addAction(MainConstants.BROADCAST_NETWORK_UNAVAILABLE)
            addAction(MainConstants.BROADCAST_AVATAR_UPDATED)
            addAction(MainConstants.BROADCAST_SSO_TOKEN_MISMATCH)
            addAction(MainConstants.BROADCAST_ACCOUNT_PROJECTS_SYNC_FAILED)
            addAction(MainConstants.BROADCAST_ACCOUNT_PROJECTS_SYNCED)
        }
        ContextCompat.registerReceiver(this, mBroadcastReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
    }

    private val mBroadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            if (intent?.action == null) return
            when (intent.action) {
                MainConstants.BROADCAST_PROJECT_SYNC_FAILED -> {
                    val errorMessage = intent.getStringExtra(MainConstants.BROADCAST_ERROR_MESSAGE)
                    val projectId = intent.getLongExtra(MainConstants.BROADCAST_PROJECT_ID, 0)
                    if (projectId != 0L) {
                        lifecycleScope.launch {
                            val project = withContext(Dispatchers.IO) { db.getProject(projectId) } ?: return@launch
                            viewModel.showDialog(
                                title = getString(R.string.dialog_sync_error_title),
                                message = getString(R.string.dialog_sync_error_msg, project.name, errorMessage),
                                positiveText = getString(R.string.simple_close),
                                icon = Icons.Default.Sync
                            )
                        }
                    }
                }
                MainConstants.BROADCAST_PROJECT_SYNCED -> {
                    setupDrawerProjects()
                    refreshLists()
                }
                MainConstants.BROADCAST_SYNC_PROJECT -> {
                    synchronize(SyncTrigger.PROJECT_OPEN)
                }
                MainConstants.BROADCAST_NETWORK_AVAILABLE -> {
                }
                MainConstants.BROADCAST_NETWORK_UNAVAILABLE -> {
                }
                MainConstants.BROADCAST_SSO_TOKEN_MISMATCH -> {
                    viewModel.showDialog(
                        title = getString(R.string.dialog_sync_error_title),
                        message = getString(R.string.error_token_mismatch),
                        positiveText = getString(R.string.simple_close),
                        icon = Icons.Default.Sync
                    )
                }
                MainConstants.BROADCAST_AVATAR_UPDATED -> {
                    val memberId = intent.getLongExtra(MainConstants.BROADCAST_AVATAR_UPDATED_MEMBER, 0)
                    if (memberId == 0L) updateAvatarInDrawer(true) else refreshLists()
                }
                MainConstants.BROADCAST_ACCOUNT_PROJECTS_SYNCED -> {
                    setupDrawerProjects()
                    val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
                    lifecycleScope.launch {
                        val dbProjects = withContext(Dispatchers.IO) { db.projects }
                        if (prefs.getLong("selected_project", 0) == 0L && dbProjects.isNotEmpty()) {
                            setSelectedProject(dbProjects[0].id)
                            refreshLists()
                            if (db.cowspentServerSyncHelper.isSyncPossible) {
                                db.cowspentServerSyncHelper.addCallbackPull(syncCallBack)
                                synchronize(SyncTrigger.PROJECT_OPEN)
                            }
                        }
                        syncNewlyDiscoveredProjects(dbProjects)
                    }
                }
            }
        }
    }
}
