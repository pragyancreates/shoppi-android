package com.shoppi.designsystem.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Assignment
import androidx.compose.material.icons.automirrored.filled.Help
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.MenuOpen
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.Camera
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FlashlightOff
import androidx.compose.material.icons.filled.FlashlightOn
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.LocalShipping
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * The locked Shoppi icon set: one Material icon family (filled /
 * automirrored), centralized in :core:designsystem.
 *
 * Lock rule: after Task 3, feature and shell code must not import icon
 * vectors directly; they consume ShoppiIcons (or a component's
 * ImageVector param) instead. Add a vector here when a screen needs
 * one - do not hand-copy vector path data and do not introduce a
 * second icon family. Components take ImageVector params and never
 * draw their own icons, except for built-in affordances (password
 * visibility toggle, search clear) which use this set internally.
 *
 * Inventory: mirrors exactly the vectors ShoppiShell.kt used at the
 * time of locking (Add, Assignment, Book, Dashboard, Help, Inventory2,
 * LocalShipping, Lock, Menu, MenuBook, MenuOpen, MoreHoriz,
 * Notifications, People, QrCodeScanner, ReceiptLong, Search, Settings,
 * UploadFile), plus Task 1/2 component needs (Visibility /
 * Download was added for the Task 10 catalog CSV export action.
 * VisibilityOff for the password toggle, Close for search-clear, and
 * Check / Error / Info for state affordances callers may pass in).
 * MoreVert was added for the compact shell top-bar overflow menu.
 * ExpandMore was added for the onboarding State dropdown affordance.
 * Share was added for the M12 invoice document actions (Task 6).
 * Payments was added for the M13 Receipts shell destination.
 * Camera / FlashlightOn / FlashlightOff / PhotoLibrary were added for
 * the M17 scanner sheets (core:scanner).
 * AutoAwesome / Schedule / TrendingDown / Warning were added for the
 * M19 insights surfaces (feature:analytics).
 * BarChart was added for the M19 analytics shell destination.
 */
object ShoppiIcons {
    val Add: ImageVector = Icons.Filled.Add
    val AutoAwesome: ImageVector = Icons.Filled.AutoAwesome
    val BarChart: ImageVector = Icons.Filled.BarChart
    val Archive: ImageVector = Icons.Filled.Archive
    val Assignment: ImageVector = Icons.AutoMirrored.Filled.Assignment
    val Book: ImageVector = Icons.Filled.Book
    val Camera: ImageVector = Icons.Filled.Camera
    val Check: ImageVector = Icons.Filled.Check
    val Close: ImageVector = Icons.Filled.Close
    val Dashboard: ImageVector = Icons.Filled.Dashboard
    val Download: ImageVector = Icons.Filled.Download
    val Error: ImageVector = Icons.Filled.Error
    val Edit: ImageVector = Icons.Filled.Edit
    val ExpandMore: ImageVector = Icons.Filled.ExpandMore
    val FlashlightOff: ImageVector = Icons.Filled.FlashlightOff
    val FlashlightOn: ImageVector = Icons.Filled.FlashlightOn
    val Help: ImageVector = Icons.AutoMirrored.Filled.Help
    val Info: ImageVector = Icons.Filled.Info
    val Inventory2: ImageVector = Icons.Filled.Inventory2
    val LocalShipping: ImageVector = Icons.Filled.LocalShipping
    val Lock: ImageVector = Icons.Filled.Lock
    val Menu: ImageVector = Icons.Filled.Menu
    val MenuBook: ImageVector = Icons.AutoMirrored.Filled.MenuBook
    val MenuOpen: ImageVector = Icons.AutoMirrored.Filled.MenuOpen
    val MoreHoriz: ImageVector = Icons.Filled.MoreHoriz
    val MoreVert: ImageVector = Icons.Filled.MoreVert
    val Notifications: ImageVector = Icons.Filled.Notifications
    val Payments: ImageVector = Icons.Filled.Payments
    val People: ImageVector = Icons.Filled.People
    val PhotoLibrary: ImageVector = Icons.Filled.PhotoLibrary
    val Print: ImageVector = Icons.Filled.Print
    val QrCodeScanner: ImageVector = Icons.Filled.QrCodeScanner
    val ReceiptLong: ImageVector = Icons.AutoMirrored.Filled.ReceiptLong
    val Schedule: ImageVector = Icons.Filled.Schedule
    val Search: ImageVector = Icons.Filled.Search
    val Settings: ImageVector = Icons.Filled.Settings
    val Share: ImageVector = Icons.Filled.Share
    val TrendingDown: ImageVector = Icons.AutoMirrored.Filled.TrendingDown
    val UploadFile: ImageVector = Icons.Filled.UploadFile
    val Warning: ImageVector = Icons.Filled.Warning
    val Visibility: ImageVector = Icons.Filled.Visibility
    val VisibilityOff: ImageVector = Icons.Filled.VisibilityOff
}